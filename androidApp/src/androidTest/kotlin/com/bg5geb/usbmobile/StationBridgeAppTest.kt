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

package com.bg5geb.usbmobile

import android.content.Context
import android.net.Uri
import androidx.activity.compose.setContent
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.lifecycle.ViewModelProvider
import com.bg5geb.usbmobile.shared.AppVersion
import com.bg5geb.usbmobile.shared.bridge.ConfigNumber
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Contact
import com.bg5geb.usbmobile.shared.bridge.Dac
import com.bg5geb.usbmobile.shared.bridge.DeviceInfo
import com.bg5geb.usbmobile.shared.bridge.Failure
import com.bg5geb.usbmobile.shared.bridge.KeyboardKey
import com.bg5geb.usbmobile.shared.bridge.RadioModel
import com.bg5geb.usbmobile.shared.bridge.RadioName
import com.bg5geb.usbmobile.shared.bridge.Rs232
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.bridge.TargetKind
import com.bg5geb.usbmobile.shared.dxcc.DxccResolver
import com.bg5geb.usbmobile.shared.ft8.Ft8DecodeDepth
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.log.QsoWorkedIndex
import com.bg5geb.usbmobile.shared.qso.Ft8Tuning
import com.bg5geb.usbmobile.shared.radio.FrequencySource
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.AudioInputLevel
import com.bg5geb.usbmobile.shared.reception.DecodeMessageFilter
import com.bg5geb.usbmobile.shared.reception.DecodeSortOrder
import com.bg5geb.usbmobile.shared.reception.FT8_MODE_DESCRIPTOR
import com.bg5geb.usbmobile.shared.reception.Ft8SlotRecord
import com.bg5geb.usbmobile.shared.reception.ModeOutput
import com.bg5geb.usbmobile.shared.reception.ModeResultKind
import com.bg5geb.usbmobile.shared.reception.NONE_MODE_DESCRIPTOR
import com.bg5geb.usbmobile.shared.reception.ReceptionModeDescriptor
import com.bg5geb.usbmobile.shared.reception.ReceptionModeId
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import com.bg5geb.usbmobile.shared.reception.ReceptionStatus
import com.bg5geb.usbmobile.shared.reception.SlotSyncState
import com.bg5geb.usbmobile.shared.reception.TextDecodeItem
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test

class StationBridgeAppTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun tab(title: Int) = compose.onNode(hasText(compose.activity.getString(title)) and isSelectable())
    private fun icon(id: Int) = compose.onNodeWithContentDescription(compose.activity.getString(id))
    private fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

    @Test
    fun offlineNavigationAndRecreationKeepEachTabsStateAndSession() {
        val session = compose.runOnIdle { ViewModelProvider(compose.activity)[DeviceViewModel::class.java].session }
        tab(R.string.device).assertIsSelected()
        tab(R.string.settings).performClick()
        text(R.string.connection_help).performScrollTo().performClick()
        text(R.string.connection_steps).performScrollTo()
        tab(R.string.spectrum).performClick()
        text(R.string.reception_connect).assertDoesNotExist()
        text(R.string.waterfall_status_off).performClick()
        tab(R.string.device).assertIsSelected()
        tab(R.string.decode).performClick()
        compose.onNodeWithTag("decode_mode_selector").performClick()
        compose.onNode(hasText("FT8") and isSelectable()).assertIsSelected().performClick()
        text(R.string.go_device).performClick()
        tab(R.string.device).assertIsSelected()
        compose.activityRule.scenario.recreate()
        tab(R.string.device).assertIsSelected()
        tab(R.string.settings).performClick()
        text(R.string.connection_steps).assertIsDisplayed()
        compose.runOnIdle {
            assertSame(session, ViewModelProvider(compose.activity)[DeviceViewModel::class.java].session)
            assertEquals(Connection.CLOSED, session.currentState.connection)
        }
    }

    @Test
    fun qsoSharesTuningAndFollowsModeChangesAcrossTabs() {
        val device = compose.runOnIdle { ViewModelProvider(compose.activity)[DeviceViewModel::class.java] }
        val selector = compose.onNodeWithTag("decode_mode_selector")
        val dial = compose.onNodeWithTag("decode_frequency")
        val txLabel = compose.activity.getString(R.string.tx_freq_hz, device.reception.currentState.txFreqHz)

        tab(R.string.qso).performClick()
        compose.waitUntil(5_000) { device.reception.currentState.active && device.radio.currentState.active }
        tab(R.string.qso).assertIsSelected()
        dial.assertIsDisplayed().assertIsNotEnabled()
        icon(R.string.search_decodes).assertDoesNotExist()
        icon(R.string.clear_decodes).assertDoesNotExist()
        text(R.string.go_device).assertDoesNotExist()
        text(R.string.waterfall_toggle_nr).assertDoesNotExist()
        compose.onNodeWithText(txLabel).assertIsDisplayed()
        icon(R.string.logbook).assertIsNotEnabled()
        text(R.string.enable_tx).assertIsNotEnabled()
        compose.onNodeWithTag("dx_call").assertIsDisplayed()

        selector.performClick()
        text(R.string.mode_none).performClick()
        compose.waitUntil(5_000) { !device.radio.currentState.active }
        dial.assertDoesNotExist()
        text(R.string.select_mode_first).assertIsDisplayed()
        compose.onNodeWithTag("dx_call").assertDoesNotExist()
        tab(R.string.decode).performClick()
        text(R.string.select_mode_first).assertIsDisplayed()

        tab(R.string.spectrum).performClick()
        selector.assertTextEquals(compose.activity.getString(R.string.mode_none)).performClick()
        compose.onNodeWithText("FT8").performClick()
        compose.waitUntil(5_000) { device.radio.currentState.active }
        dial.assertIsDisplayed()
        compose.onNodeWithText(txLabel).assertIsDisplayed()
        tab(R.string.decode).performClick()
        dial.assertIsDisplayed()
        compose.onNodeWithText(txLabel).assertDoesNotExist()
        tab(R.string.qso).performClick()
        compose.activityRule.scenario.recreate()
        tab(R.string.qso).assertIsSelected()
        dial.assertIsDisplayed()
        tab(R.string.settings).performClick()
        compose.waitUntil(5_000) { !device.radio.currentState.active }
        selector.assertDoesNotExist()
    }

    @Test
    fun selectionOnlyPreparesAndDoubleTapOpensFilteredMonitorWithoutChangingDecodeFilter() {
        val first = Ft8Message(callsignFrom = "JA1ABC", callsignTo = "CQ", extraInfo = "PM95", freqHz = 1200f, snr = -8)
        val other = first.copy(callsignFrom = "HL2XYZ", extraInfo = "PM37", freqHz = 2300f)
        val mine = first.copy(callsignTo = "BG5GEB", callsignFrom = "K1ABC", extraInfo = "-12", freqHz = 1870f)
        val rx = ReceptionState(ft8Slots = listOf(Ft8SlotRecord(0L, listOf(first, other, mine))))
        val open = mutableStateOf(false)
        val rig = RigFrequencyState(effectiveFreqHz = 14_074_000L)
        lateinit var preferences: AppPreferences
        lateinit var device: DeviceViewModel
        compose.activityRule.scenario.onActivity { activity ->
            device = ViewModelProvider(activity)[DeviceViewModel::class.java]
            preferences = AppPreferences(activity.getSharedPreferences("qso_monitor_test", Context.MODE_PRIVATE)).apply {
                callsign = "BG5GEB"
                grid = "OL97"
                decodeFilter = DecodeMessageFilter.CQ
                txFreqHz = 1900
                sameFrequency = false
                holdTx = true
            }
            val qso = device.qso
            activity.setContent {
                if (open.value) {
                    QsoScreen(SessionState(), rx, preferences, device.reception, rig, {}, null,
                        qso, qso.state.collectAsState().value)
                } else {
                    DecodeScreen(SessionState(), rx, preferences, device.reception, {}, rig, {}, null, qso) { open.value = true }
                }
            }
        }
        compose.runOnIdle { device.qso.setStation(preferences.callsign, preferences.grid) }
        compose.onNodeWithText("01.01.70 00:00:00 UTC").assertIsDisplayed()
        compose.onNodeWithText("20m").assertIsDisplayed()
        val row = compose.onNodeWithText("CQ JA1ABC PM95")
        row.performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals(false, open.value)
            assertEquals("JA1ABC BG5GEB OL97", device.qso.currentState.preview)
            assertEquals(1200, preferences.tuning.rxHz)
            assertEquals(1900, preferences.tuning.txHz)
        }
        row.performTouchInput { doubleClick() }
        compose.onNodeWithTag("dx_call").assertIsDisplayed()
        compose.onNodeWithText("PM95").assertIsDisplayed()
        val japan = checkNotNull(DxccResolver.lookup("JA1ABC")).localizedName(compose.activity)
        compose.onNodeWithText("01.01.70 00:00:00 UTC").assertIsDisplayed()
        compose.onNodeWithText("20m").assertIsDisplayed()
        compose.onNodeWithText("CQ JA1ABC PM95").assertTextEquals("CQ JA1ABC PM95", japan, "-08", "1200", "0.0")
        compose.onNodeWithText("BG5GEB K1ABC -12").assertIsDisplayed()
        compose.onNodeWithText("CQ HL2XYZ PM37").assertDoesNotExist()
        text(R.string.qso_device).assertIsDisplayed()
        text(R.string.filter_all).assertDoesNotExist()
        text(R.string.split_reply).performClick()
        compose.runOnIdle { assertEquals(1200, preferences.tuning.txHz) }
        text(R.string.linked_reply).performClick()
        compose.runOnIdle { assertEquals(false, preferences.tuning.linked) }
        compose.onNodeWithTag("tx_option_3").assertDoesNotExist()
        compose.onNodeWithTag("tx_selector").performClick()
        compose.onNodeWithText("JA1ABC BG5GEB R-08").assertIsDisplayed()
        compose.onNodeWithTag("tx_option_3").performClick()
        val preview = compose.onNodeWithTag("tx_preview", useUnmergedTree = true)
        preview.assertTextEquals("JA1ABC BG5GEB R-08")
        compose.onNodeWithTag("tx_selector").performClick()
        val input = compose.onNodeWithTag("tx_custom_input")
        input.performScrollTo().performTextReplacement("12345678901234")
        input.performImeAction()
        text(R.string.tx_custom_invalid).assertIsDisplayed()
        input.performTextReplacement("TNX 73")
        input.performImeAction()
        preview.assertTextEquals("TNX 73")
        compose.runOnIdle { assertEquals(false, device.qso.currentState.armed) }
        compose.runOnIdle { assertEquals(DecodeMessageFilter.CQ, preferences.decodeFilter) }
        text(R.string.clear_dx).performClick()
        preview.assertTextEquals("CQ BG5GEB OL97")
        compose.runOnIdle {
            assertEquals(6, device.qso.currentState.txNumber)
            assertEquals(false, device.qso.currentState.armed)
        }
    }

    @Test
    fun predictiveTouchesSpanRowsAndAllowCorrectionInTheOtherList() {
        val a = Ft8Message(callsignFrom = "JA1ABC", callsignTo = "K1ABC", extraInfo = "-09", freqHz = 1200f)
        val b = a.copy(callsignFrom = "HL2XYZ", callsignTo = "CQ", extraInfo = "PM37", freqHz = 1205f)
        val rx = mutableStateOf(ReceptionState(ft8Slots = listOf(Ft8SlotRecord(0L, listOf(a, b)))))
        val open = mutableStateOf(false)
        val rig = RigFrequencyState()
        lateinit var device: DeviceViewModel
        lateinit var prefs: AppPreferences
        compose.activityRule.scenario.onActivity { activity ->
            device = ViewModelProvider(activity)[DeviceViewModel::class.java]
            prefs = AppPreferences(activity.getSharedPreferences("touch_test", Context.MODE_PRIVATE)).apply {
                callsign = "BG5GEB"
                grid = "OL97"
                decodeFilter = DecodeMessageFilter.ALL
            }
            val qso = device.qso
            activity.setContent {
                MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
                    Surface(Modifier.systemBarsPadding()) {
                        if (open.value) {
                            QsoScreen(SessionState(), rx.value, prefs, device.reception, rig, {}, QsoWorkedIndex.EMPTY,
                                qso, qso.state.collectAsState().value)
                        } else {
                            DecodeScreen(SessionState(), rx.value, prefs, device.reception, {}, rig, {},
                                QsoWorkedIndex.EMPTY, qso) { open.value = true }
                        }
                    }
                }
            }
        }
        val qso = device.qso
        compose.runOnIdle { qso.setStation(prefs.callsign, prefs.grid) }
        val original = compose.onNodeWithText("K1ABC JA1ABC -09")
        original.performTouchInput { swipeUp() }
        compose.mainClock.advanceTimeBy(600)
        compose.runOnIdle { assertEquals("", qso.currentState.dxCall) }
        original.performTouchInput { longClick(center.copy(y = height * .85f)) }
        text(R.string.message_detail).assertIsDisplayed()
        compose.onNodeWithText("1200 Hz").assertIsDisplayed()
        text(R.string.cancel).performClick()
        compose.runOnIdle { assertEquals("", qso.currentState.dxCall) }
        original.performTouchInput { down(center.copy(y = height * .86f)) }
        compose.runOnIdle {
            val other = b.copy(callsignFrom = "VK2ABC")
            rx.value = ReceptionState(ft8Slots = listOf(Ft8SlotRecord(0L, listOf(a, other, b))))
        }
        original.performTouchInput { up() }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals("HL2XYZ", qso.currentState.dxCall)
            assertEquals(false, open.value)
            rx.value = ReceptionState(ft8Slots = listOf(Ft8SlotRecord(0L, listOf(a, b))))
            qso.setStation("BG5GEB", "OL99")
        }
        original.performTouchInput { doubleClick(center.copy(y = height * .86f)) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals(false, open.value)
            assertEquals("HL2XYZ", qso.currentState.dxCall)
            assertEquals(1205, prefs.tuning.rxHz)
            open.value = true
        }
        original.performTouchInput { click(center.copy(y = height * .86f)) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals("JA1ABC", qso.currentState.dxCall)
            assertEquals(1200, prefs.tuning.rxHz)
            qso.clearDx()
            open.value = false
        }
        original.performTouchInput { click(center.copy(y = height * .86f)) }
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertEquals("JA1ABC", qso.currentState.dxCall)
            qso.setStation("BG5GEB", "OL98")
        }
        original.performTouchInput {
            click(center.copy(y = height * .9f))
            advanceEventTime(100)
            click(center.copy(y = height * 1.1f))
        }
        compose.onNodeWithTag("dx_call").assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(true, open.value)
            assertEquals("HL2XYZ", qso.currentState.dxCall)
        }
    }

    @Test
    fun noneKeepsTheModeMenuAndHidesDecodeAndSpectrumOverlays() {
        val reception = compose.runOnIdle { ViewModelProvider(compose.activity)[DeviceViewModel::class.java].reception }
        tab(R.string.decode).performClick()
        val selector = compose.onNodeWithTag("decode_mode_selector")
        val menuPosition = selector.fetchSemanticsNode().boundsInRoot.topLeft
        selector.performClick()
        text(R.string.mode_none).performClick()
        compose.waitUntil(5_000) { reception.currentState.activeModeId == ReceptionModeId.NONE }
        val none = compose.activity.getString(R.string.mode_none)
        selector.assertIsDisplayed().assertTextEquals(none)
        assertEquals(menuPosition, selector.fetchSemanticsNode().boundsInRoot.topLeft)
        compose.onNodeWithTag("decode_mode_info").assertIsDisplayed()
        text(R.string.select_mode_first).assertIsDisplayed().assertHasNoClickAction()
        text(R.string.go_device).assertDoesNotExist()
        text(R.string.reception_connect).assertDoesNotExist()
        compose.onNodeWithText("FT8").assertDoesNotExist()

        val txLabel = compose.activity.getString(R.string.tx_freq_hz, reception.currentState.txFreqHz)
        tab(R.string.spectrum).performClick()
        text(R.string.waterfall_toggle_nr).assertIsDisplayed()
        text(R.string.waterfall_toggle_msg).assertDoesNotExist()
        compose.onNodeWithText(txLabel).assertDoesNotExist()

        tab(R.string.decode).performClick()
        selector.performClick()
        compose.onNode(hasText(none) and isSelectable()).assertIsSelected()
        compose.onNodeWithText("FT8").performClick()
        compose.waitUntil(5_000) { reception.currentState.activeModeId == ReceptionModeId.FT8 }
        compose.onNodeWithTag("decode_mode_info").assertDoesNotExist()
        text(R.string.select_mode_first).assertDoesNotExist()
        text(R.string.go_device).assertIsDisplayed()
        tab(R.string.spectrum).performClick()
        text(R.string.waterfall_toggle_msg).assertIsDisplayed()
        compose.onNodeWithText(txLabel).assertIsDisplayed()
    }

    @Test
    fun deviceInfoAndReconnectFailureFollowTheSession() {
        val info = DeviceInfo(2, "USB", "esp32c3", "02:A0:05:00:1A:2B", "USB-001A2B", "dev", "1234abcd", 3)
        val state = mutableStateOf(SessionState(connection = Connection.CONNECTED, deviceInfo = info))
        compose.activityRule.scenario.onActivity { activity ->
            val session = ViewModelProvider(activity)[DeviceViewModel::class.java].session
            activity.setContent {
                ConnectionScreen(state.value, false, {}, session, mutableMapOf(), {})
            }
        }
        for (value in listOf(info.ssid, info.apMac, info.chip, info.firmwareLabel)) {
            compose.onNodeWithText(value, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
        compose.runOnIdle { state.value = SessionState(connection = Connection.FAILED, failure = Failure.DEVICE_CHANGED) }
        text(R.string.device_info).assertDoesNotExist()
        text(R.string.device_changed).performScrollTo().assertIsDisplayed()
        icon(R.string.retry).assertHasClickAction()
        compose.runOnIdle { state.value = SessionState(connection = Connection.FAILED, failure = Failure.DEVICE_INFO_UNAVAILABLE) }
        text(R.string.device_info_unavailable).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun successfulConnectionOnlyReturnsToAnExplicitSource() {
        val state = mutableStateOf(SessionState())
        compose.activityRule.scenario.onActivity { activity ->
            val preferences = AppPreferences(activity.getSharedPreferences("test", Context.MODE_PRIVATE))
            val device = ViewModelProvider(activity)[DeviceViewModel::class.java]
            val logbook = ViewModelProvider(activity)[LogbookViewModel::class.java]
            activity.setContent {
                StationBridgeApp(state.value, preferences, false, connect = {
                    state.value = SessionState(connection = Connection.CONNECTED)
                }, disconnect = { state.value = SessionState() }, session = device.session, logbook = logbook,
                    radio = device.radio, reception = device.reception, qso = device.qso)
            }
        }
        tab(R.string.decode).performClick()
        text(R.string.go_device).performClick()
        icon(R.string.connect).performScrollTo().performClick()
        tab(R.string.decode).assertIsSelected()
        tab(R.string.device).performClick()
        icon(R.string.disconnect).performScrollTo().performClick()
        tab(R.string.spectrum).performClick()
        text(R.string.waterfall_status_off).performClick()
        tab(R.string.settings).performClick()
        tab(R.string.device).performClick()
        icon(R.string.connect).performScrollTo().performClick()
        tab(R.string.device).assertIsSelected()
    }

    @Test
    fun radioModelOpensAsDedicatedPageWithNoticeAtBottom() {
        val direct = RadioModel(
            12, 14, TargetKind.SLOT_UART, TargetKind.NONE, Dac.MIC, 3, Rs232.GENERAL, 2, true, listOf(4800),
        )
        val adapter = direct.copy(id = 13)
        val submitted = mutableListOf<Int>()
        val closed = mutableListOf<Unit>()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                RadioModelScreen(direct, listOf(direct, adapter), back = { closed.add(Unit) }) { submitted.add(it) }
            }
        }
        compose.onNode(isDialog()).assertDoesNotExist()
        text(R.string.aux_audio).assertDoesNotExist()
        val adapterBounds = text(R.string.ts50_adapter).fetchSemanticsNode().boundsInRoot
        val noticeBounds = text(R.string.switch_notice).fetchSemanticsNode().boundsInRoot
        assert(noticeBounds.top > adapterBounds.bottom)
        compose.onNode(hasText(compose.activity.getString(R.string.ts50_direct)) and isSelectable())
            .assertIsSelected().performClick()
        compose.runOnIdle {
            assertEquals(emptyList<Int>(), submitted)
            assertEquals(1, closed.size)
        }
        text(R.string.ts50_adapter).performClick()
        compose.runOnIdle { assertEquals(listOf(13), submitted) }
    }

    @Test
    fun keyboardMappingExplainsCwAndAllowsChangingAndClearingAKey() {
        val contact = mutableStateOf(Contact.CW)
        val key = mutableStateOf(KeyboardKey.OFF)
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                Page(R.string.keying) {
                    Section(if (contact.value == Contact.CW) R.string.cw else R.string.ptt) {
                        KeyboardMapping(contact.value, key.value, true) { key.value = it }
                    }
                }
            }
        }
        text(R.string.keyboard_cw_help).performScrollTo().assertIsDisplayed()
        text(R.string.usage).performScrollTo().performClick()
        text(R.string.key_right_ctrl).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(KeyboardKey.RIGHT_CTRL, key.value) }
        text(R.string.key_right_ctrl).performClick()
        text(R.string.key_menu).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(KeyboardKey.MENU, key.value) }
        text(R.string.key_menu).performClick()
        text(R.string.line_off).performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(KeyboardKey.OFF, key.value)
            contact.value = Contact.PTT
        }
        text(R.string.keyboard_cw_help).assertDoesNotExist()
    }

    @Test
    fun inlineNumbersDropIncompleteInputAndReflectDiscardedEdits() {
        val speed = mutableStateOf(20)
        val invalid = mutableStateOf<String?>(null)
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val value = speed.value.toString()
                InlineNumber(
                    label = R.string.speed,
                    display = value,
                    current = speed.value,
                    initial = value,
                    hint = activity.getString(R.string.speed_help),
                    onInvalidChange = { invalid.value = it },
                    parse = ConfigNumber.WPM::parse,
                ) { speed.value = it }
            }
        }
        text(R.string.speed).performClick()
        val editor = compose.onNode(hasSetTextAction())
        editor.performTextReplacement("6")
        compose.runOnIdle {
            assertEquals(6, speed.value)
            assertEquals(null, invalid.value)
        }
        editor.performTextReplacement("61")
        text(R.string.done).assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(20, speed.value)
            assertEquals(compose.activity.getString(R.string.speed_help), invalid.value)
        }
        editor.performTextReplacement("26")
        compose.runOnIdle {
            assertEquals(26, speed.value)
            assertEquals(null, invalid.value)
            speed.value = 20
        }
        editor.assertDoesNotExist()
        compose.onNodeWithText("20").assertExists()
    }

    @Test
    fun invalidVidInputRevertsUnsetOriginalInsteadOfKeepingValidPrefix() {
        val vid = mutableStateOf(0)
        val invalid = mutableStateOf<String?>(null)
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val formatted = ConfigNumber.VID.format(vid.value)
                InlineNumber(
                    label = R.string.vid,
                    display = formatted,
                    current = vid.value,
                    initial = formatted,
                    hint = activity.getString(R.string.vid_help),
                    onInvalidChange = { invalid.value = it },
                    parse = ConfigNumber.VID::parse,
                ) { vid.value = it }
            }
        }
        text(R.string.vid).performClick()
        val editor = compose.onNode(hasSetTextAction())
        editor.performTextReplacement("1234")
        compose.runOnIdle {
            assertEquals(0x1234, vid.value)
            assertEquals(null, invalid.value)
        }
        editor.performTextReplacement("12345")
        text(R.string.done).assertIsNotEnabled()
        compose.runOnIdle {
            assertEquals(0, vid.value)
            assertEquals(compose.activity.getString(R.string.vid_help), invalid.value)
        }
    }

    @Test
    fun preferencesStayInSettingsAndPersistAcrossRecreation() {
        val store = compose.activity.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val original = AppPreferences(store)
        try {
            tab(R.string.settings).performClick()
            text(R.string.callsign).performScrollTo().performTextReplacement("BG5GEB")
            text(R.string.grid).performTextReplacement("OM89")
            text(R.string.grid).performImeAction()
            text(R.string.theme).performScrollTo().performClick()
            compose.onNode(hasText(compose.activity.getString(R.string.dark_theme)) and isSelectable()).performClick()
            if (!original.keepAwake) text(R.string.keep_awake).performScrollTo().performClick()
            if (!original.noiseReduction) text(R.string.reduce_noise).performScrollTo().performClick()
            text(R.string.mark_messages).assertExists()
            if (original.showDxcc) text(R.string.show_dxcc).performScrollTo().performClick()
            text(R.string.spectrum_width).performScrollTo().performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            val width = compose.onNode(hasSetTextAction() and hasText(compose.activity.getString(R.string.spectrum_width)))
            width.performTextReplacement("5001")
            text(R.string.done).assertIsNotEnabled()
            width.performTextReplacement("3160")
            text(R.string.done).performClick()
            tab(R.string.spectrum).performClick()
            text(R.string.spectrum_preferences).assertDoesNotExist()
            text(R.string.spectrum_width).assertDoesNotExist()
            text(R.string.waterfall_toggle_nr).assertIsDisplayed()
            text(R.string.waterfall_toggle_msg).assertIsDisplayed()
            compose.activityRule.scenario.recreate()
            tab(R.string.spectrum).assertIsSelected()
            tab(R.string.settings).performClick()
            text(R.string.dark_theme).performScrollTo().assertIsDisplayed()
            text(R.string.keep_awake).assertIsOn()
            text(R.string.reduce_noise).assertIsOn()
            text(R.string.show_dxcc).performScrollTo().assertIsOff()
            compose.onNodeWithText(compose.activity.getString(R.string.width_hz, 3160)).assertExists()
            compose.onNodeWithText("BG5GEB").assertExists()
            compose.onNodeWithText("OM89").assertExists()
        } finally {
            AppPreferences(store).apply {
                callsign = original.callsign
                grid = original.grid
                theme = original.theme
                keepAwake = original.keepAwake
                noiseReduction = original.noiseReduction
                showDxcc = original.showDxcc
                spectrumWidth = original.spectrumWidth
            }
        }
    }

    @Test
    fun logbookActionsAreGroupedAndImportPreviewCanBeCancelledAfterRecreation() {
        val model = compose.runOnIdle { ViewModelProvider(compose.activity)[LogbookViewModel::class.java] }
        tab(R.string.settings).performClick()
        compose.waitUntil(5_000) { model.recordCount != null }
        val countText = compose.activity.getString(R.string.log_count, checkNotNull(model.recordCount))
        val positions = listOf(
            text(R.string.tx_frequency_mode),
            text(R.string.logbook),
            text(R.string.import_log),
            text(R.string.export_log),
            compose.onNodeWithText(countText),
            text(R.string.about),
        ).map { it.fetchSemanticsNode().positionInRoot.y }
        assertEquals(positions.sorted(), positions)
        text(R.string.import_log).performScrollTo().assertIsDisplayed().assertHasClickAction()
        text(R.string.export_log).performScrollTo().assertIsDisplayed().assertHasClickAction()
        compose.onNodeWithText(countText).performScrollTo().assertIsDisplayed()

        val file = File.createTempFile("logbook", ".adi", compose.activity.cacheDir)
        try {
            file.writeText("<CALL:5>K1ABC<QSO_DATE:8>20260110<TIME_ON:6>103500<MODE:2>CW<STATION_CALLSIGN:5>BA1AA<EOR>")
            compose.runOnIdle { model.inspect(Uri.fromFile(file), "BG5GEB") }
            compose.waitUntil(5_000) { model.state is LogbookState.Preview }
            compose.activityRule.scenario.recreate()
            val summary = compose.activity.getString(R.string.log_import_summary, 1, 0, 0)
            val warning = compose.activity.getString(R.string.log_callsign_mismatch, 1)
            compose.onNodeWithText("$summary\n$warning").assertIsDisplayed()
            text(R.string.confirm_import).assertHasClickAction()
            text(R.string.cancel).performClick()
            compose.onNode(isDialog()).assertDoesNotExist()
            compose.runOnIdle { assertEquals(LogbookState.Idle, model.state) }
        } finally {
            file.delete()
        }
    }

    @Test
    fun openSourceLicensesOpenAsDedicatedPageAndReturnToSettings() {
        tab(R.string.settings).performClick()
        text(R.string.open_source).performScrollTo().performClick()
        text(R.string.open_source_components).assertIsDisplayed()
        compose.onNodeWithText("Jetpack Compose", substring = true).assertExists()
        compose.onNodeWithText("TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION", substring = true).assertExists()
        compose.activityRule.scenario.recreate()
        text(R.string.open_source_components).assertIsDisplayed()
        icon(R.string.settings).performClick()
        text(R.string.about).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun aboutOpensAsDedicatedPageAtEndOfSettings() {
        assertEquals(AppVersion.code, BuildConfig.VERSION_CODE)
        assertEquals(AppVersion.androidName, BuildConfig.VERSION_NAME)
        tab(R.string.settings).performClick()
        text(R.string.about_app).performScrollTo().performClick()
        compose.onNodeWithText("USB Mobile").assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.version_value, BuildConfig.VERSION_NAME)).assertIsDisplayed()
        compose.onNodeWithText("Copyright (C) 2026 BG5GEB", substring = true).assertExists()
        compose.onNodeWithText("AGPL", substring = true).assertExists()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithText("USB Mobile").assertIsDisplayed()
        icon(R.string.settings).performClick()
        text(R.string.about_app).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun spectrumAndWaterfallMarkBothEdgesOfRxAndTxEvenWhenTheyOverlap() {
        lateinit var prefs: AppPreferences
        val widthHz = 3000
        compose.activityRule.scenario.onActivity { activity ->
            prefs = AppPreferences(activity.getSharedPreferences("spectrum_bands", Context.MODE_PRIVATE))
            prefs.spectrumWidth = widthHz
            prefs.tuning = Ft8Tuning(1200, 2100, sameFrequency = false, holdTx = true, widthHz = widthHz)
            activity.setContent {
                SpectrumScreen(SessionState(), ReceptionState(), prefs, null, {}, RigFrequencyState(), {})
            }
        }

        fun checkBands(rx: Int, tx: Int) {
            val rxEdges = setOf(rx - 25, rx + 25)
            val txEdges = setOf(tx - 25, tx + 25)
            for (tag in listOf("spectrum_strip", "spectrum_waterfall")) {
                val pixels = compose.onNodeWithTag(tag).captureToImage().toPixelMap()
                for (hz in rxEdges + txEdges + rx + tx) {
                    val x = (pixels.width * hz / widthHz)
                    val column = (0 until pixels.height).map { y -> pixels[x, y] }
                    assertEquals("$tag RX at $hz Hz", hz in rxEdges, column.any { it.green - it.red > 0.3f })
                    assertEquals("$tag TX at $hz Hz", hz in txEdges, column.any { it.red - it.green > 0.3f })
                }
            }
        }
        checkBands(1200, 2100)
        compose.runOnIdle { prefs.tuning = prefs.tuning.tune(tx = true, hz = 1250) }
        checkBands(1200, 1250)
        text(R.string.split_reply).performClick()
        checkBands(1200, 1200)
    }

    @Test
    fun spectrumHeaderChangesTheRadioDialIndependentlyOfTheTxAudioOffset() {
        val rig = mutableStateOf(
            RigFrequencyState(
                active = true, radioName = RadioName.IC7000, supportsFrequencyControl = true,
                effectiveFreqHz = 14_074_000L, source = FrequencySource.RIG, canSelectFrequency = true,
            ),
        )
        val receiving = ReceptionState(
            active = true, status = ReceptionStatus.RECEIVING,
            audioLevel = AudioInputLevel.fromPeakDbfs(-12f),
            sync = SlotSyncState(utcMillis = 9_000L, progress = 0.6f, remainingMillis = 6_000),
        )
        compose.activityRule.scenario.onActivity { activity ->
            val prefs = AppPreferences(activity.getSharedPreferences("spectrum_dial", Context.MODE_PRIVATE))
            prefs.txFreqHz = 1500
            activity.setContent {
                SpectrumScreen(
                    state = SessionState(connection = Connection.CONNECTED),
                    receptionState = receiving, preferences = prefs, reception = null, openDevice = {},
                    rig = rig.value, onSelectFrequency = { rig.value = rig.value.copy(effectiveFreqHz = it) },
                )
            }
        }
        val dial = compose.onNodeWithTag("decode_frequency")
        val audio = compose.onNodeWithText(compose.activity.getString(R.string.tx_freq_hz, 1500))
        audio.assertIsDisplayed()
        text(R.string.cycle_even).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.rx_peak_db, -12)).assertIsDisplayed()
        dial.assertTextEquals("14.074 MHz").performClick()
        compose.onNodeWithTag("dial_14090000").performClick()
        dial.assertTextEquals("14.090 MHz")
        audio.assertIsDisplayed()
    }

    @Test
    fun ft8FrequencyPickerUsesOnlyTheCurrentDialAndClosesOnSelectionOrTx() {
        val rig = mutableStateOf(
            RigFrequencyState(
                active = true, radioName = RadioName.IC7000, supportsFrequencyControl = true,
                effectiveFreqHz = 14_074_000L, source = FrequencySource.RIG,
                selectedFreqHz = 7_074_000L, canSelectFrequency = true,
            ),
        )
        val transmitting = mutableStateOf(false)
        var requested = 0L
        compose.activityRule.scenario.onActivity { activity ->
            val prefs = AppPreferences(activity.getSharedPreferences("dial_test", Context.MODE_PRIVATE))
            activity.setContent {
                DecodeScreen(
                    state = SessionState(connection = Connection.CONNECTED, transmitting = transmitting.value),
                    receptionState = ReceptionState(active = true, status = ReceptionStatus.RECEIVING),
                    preferences = prefs, reception = null, openDevice = {},
                    rig = rig.value, onSelectFrequency = { requested = it }, workedIndex = null,
                )
            }
        }
        val entry = compose.onNodeWithTag("decode_frequency")
        val list = compose.onNodeWithTag("decode_frequencies")
        entry.assertTextEquals("14.074 MHz").performClick()
        compose.onNodeWithTag("dial_14074000").assertIsSelected().assertIsDisplayed()
        compose.onNodeWithTag("dial_14090000").performClick()
        list.assertDoesNotExist()
        entry.assertTextEquals("14.074 MHz")
        compose.runOnIdle {
            assertEquals(14_090_000L, requested)
            rig.value = rig.value.copy(effectiveFreqHz = requested)
        }
        entry.assertTextEquals("14.090 MHz").performClick()
        compose.onNodeWithTag("dial_14090000").assertIsSelected()
        text(R.string.dial_input).performClick()
        text(R.string.dial_custom).assertIsDisplayed()
        val field = compose.onNode(hasSetTextAction())
        field.performTextReplacement("14.074")
        text(R.string.dial_apply).assertIsNotEnabled()
        field.performTextReplacement("14074")
        text(R.string.dial_apply).performClick()
        compose.runOnIdle {
            assertEquals(14_074_000L, requested)
            rig.value = rig.value.copy(effectiveFreqHz = requested)
        }
        entry.assertTextEquals("14.074 MHz").performClick()
        compose.runOnIdle { transmitting.value = true }
        list.assertDoesNotExist()
        entry.assertIsNotEnabled()
        compose.runOnIdle { transmitting.value = false }
        list.assertDoesNotExist()
    }

    @Test
    fun decodeScreenFiltersMessagesAndSupportsExtendedModes() {
        val ft4Id = ReceptionModeId("FT4")
        val sstvId = ReceptionModeId("SSTV")
        val ft4Mode = ReceptionModeDescriptor(
            id = ft4Id,
            name = "FT4",
            periodSeconds = 8,
            resultKind = ModeResultKind.TEXT_MESSAGES,
            supportsTransmit = true,
            periodMillis = 7_500L,
        )
        val sstvMode = ReceptionModeDescriptor(
            id = sstvId,
            name = "SSTV",
            periodSeconds = 0,
            resultKind = ModeResultKind.IMAGE,
            supportsTransmit = false,
            periodMillis = 0L,
        )
        val ft8Slots = listOf(
            Ft8SlotRecord(
                slotUtcMillis = 15_000L,
                sequenceId = 1L,
                messages = listOf(
                    Ft8Message(
                        utcMillis = 15_000L,
                        callsignTo = "CQ",
                        callsignFrom = "JA1ABC",
                        extraInfo = "PM95",
                        maidenGrid = "PM95",
                        snr = -5,
                        timeSec = 0.2f,
                        freqHz = 1200f,
                    ),
                    Ft8Message(
                        utcMillis = 15_000L,
                        callsignTo = "BG5GEB",
                        callsignFrom = "K1XYZ",
                        extraInfo = "-10",
                        snr = -10,
                        timeSec = -0.1f,
                        freqHz = 1500f,
                    ),
                    Ft8Message(
                        utcMillis = 15_000L,
                        i3 = 0,
                        n3 = 1,
                        callsignTo = "W1AW",
                        dxCallTo2 = "BG5GEB",
                        report = -7,
                        snr = -8,
                        timeSec = 0.0f,
                        freqHz = 780f,
                    ),
                ),
            ),
        )
        val receptionState = mutableStateOf(
            ReceptionState(
                active = true,
                status = ReceptionStatus.RECEIVING,
                activeModeId = ReceptionModeId.FT8,
                availableModes = listOf(NONE_MODE_DESCRIPTOR, FT8_MODE_DESCRIPTOR, ft4Mode, sstvMode),
                sync = SlotSyncState(
                    utcMillis = 15_000L,
                    periodSeconds = 15,
                    aligned = true,
                    isEvenSlot = true,
                    explicitPeriodMillis = 15_000L,
                ),
                ft8Slots = ft8Slots,
                modeOutputs = mapOf(
                    ReceptionModeId.FT8 to ModeOutput.Ft8Output(ft8Slots, 1),
                    ft4Id to ModeOutput.TextOutput(
                        items = listOf(TextDecodeItem(7_500L, "CQ FT4 VK2ZZZ QF56", freqHz = 1400f, snr = -3)),
                        completedSlots = 1,
                    ),
                    sstvId to ModeOutput.ImageOutput(
                        width = 320,
                        height = 256,
                        completedLines = 128,
                        totalLines = 256,
                        complete = false,
                        revision = 1L,
                    ),
                ),
            ),
        )
        lateinit var testPrefs: AppPreferences
        compose.activityRule.scenario.onActivity { activity ->
            val store = activity.getSharedPreferences("decode_test", Context.MODE_PRIVATE)
            store.edit().clear().commit()
            val prefs = AppPreferences(store).apply {
                callsign = "BG5GEB"
                decodeFilter = DecodeMessageFilter.ALL
                decodeSortOrder = DecodeSortOrder.NEWEST_FIRST
                decodeDepth = Ft8DecodeDepth.DEEP
            }
            testPrefs = prefs
            activity.setContent {
                DecodeScreen(
                    state = SessionState(connection = Connection.CONNECTED),
                    receptionState = receptionState.value,
                    preferences = prefs,
                    reception = null,
                    openDevice = {},
                    rig = RigFrequencyState(),
                    onSelectFrequency = {},
                    workedIndex = null,
                )
            }
        }

        val japanEntity = checkNotNull(DxccResolver.lookup("JA1ABC"))
        val usaEntity = checkNotNull(DxccResolver.lookup("K1XYZ"))
        val japan = japanEntity.localizedName(compose.activity)
        val japanDetail = japanEntity.detailLabel(compose.activity)
        val usa = usaEntity.localizedName(compose.activity)

        // The message, DXCC entity, and all three compact measurements share the same line.
        compose.onNodeWithText("CQ JA1ABC PM95").assertIsDisplayed()
            .assertTextEquals("CQ JA1ABC PM95", japan, "-05", "1200", "+0.2")
            .assertContentDescriptionEquals(
                compose.activity.getString(
                    R.string.decode_message_description_with_dxcc,
                    "CQ JA1ABC PM95",
                    japan,
                    "-05 dB",
                    "1200 Hz",
                    "+0.2 s",
                ),
            )
        compose.onNodeWithText("BG5GEB K1XYZ -10").assertIsDisplayed()
            .assertTextEquals("BG5GEB K1XYZ -10", usa, "-10", "1500", "-0.1")
        val longMessage = "W1AW RR73; BG5GEB <...> -7"
        val messageBounds = compose.onNodeWithText(longMessage, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        for (value in listOf("-08", "780", "0.0")) {
            val metricBounds = compose.onNodeWithText(value, useUnmergedTree = true)
                .fetchSemanticsNode().boundsInRoot
            assertEquals(messageBounds.center.y, metricBounds.center.y, 1f)
        }
        text(R.string.cycle_even).assertIsDisplayed()

        // Detail sheet includes full DXCC entity label.
        compose.onNodeWithText("CQ JA1ABC PM95").performClick()
        text(R.string.message_detail).assertIsDisplayed()
        compose.onNodeWithText(japanDetail).assertIsDisplayed()
        text(R.string.cancel).performClick()

        // Turning off DXCC removes the entity label from FT8 rows immediately.
        compose.onNodeWithText("01.01.70 00:00:15 UTC").assertIsDisplayed()
        compose.runOnIdle { testPrefs.showDxcc = false }
        compose.onNodeWithText("CQ JA1ABC PM95").assertIsDisplayed()
            .assertTextEquals("CQ JA1ABC PM95", "-05", "1200", "+0.2")
            .assertContentDescriptionEquals(
                compose.activity.getString(R.string.decode_message_description, "CQ JA1ABC PM95", "-05 dB", "1200 Hz", "+0.2 s"),
            )
        compose.runOnIdle { testPrefs.showDxcc = true }

        compose.onNodeWithText(longMessage).performClick()
        text(R.string.message_detail).assertIsDisplayed()
        compose.onNodeWithText("780 Hz").assertIsDisplayed()
        text(R.string.cancel).performClick()

        // Filter to CQ only via unique filter chip tag
        compose.onNodeWithTag("decode_filter_CQ").performClick()
        compose.onNodeWithTag("decode_filter_CQ").assertIsSelected()
        compose.onNodeWithText("CQ JA1ABC PM95").assertIsDisplayed()
        compose.onNodeWithText("BG5GEB K1XYZ -10").assertDoesNotExist()
        compose.onNodeWithText(longMessage).assertDoesNotExist()

        // Filter to Mine (includes DXpedition second recipient)
        compose.onNodeWithTag("decode_filter_TO_ME").performClick()
        compose.onNodeWithText("BG5GEB K1XYZ -10").assertIsDisplayed()
        compose.onNodeWithText(longMessage).assertIsDisplayed()
        compose.onNodeWithText("CQ JA1ABC PM95").assertDoesNotExist()

        // Reset to All and switch state to FT4 text mode; verify separate result & generic parity badge
        compose.onNodeWithTag("decode_filter_ALL").performClick()
        compose.runOnIdle {
            receptionState.value = receptionState.value.copy(
                activeModeId = ft4Id,
                sync = SlotSyncState(
                    utcMillis = 7_500L,
                    periodSeconds = 8,
                    aligned = true,
                    isEvenSlot = true,
                    explicitPeriodMillis = 7_500L,
                ),
            )
        }
        compose.onNodeWithText("CQ FT4 VK2ZZZ QF56").assertIsDisplayed()
            .assertTextEquals("CQ FT4 VK2ZZZ QF56", "-03", "1400", "--")
        compose.onNodeWithTag("decode_frequency").assertDoesNotExist()
        text(R.string.cycle_even_generic).assertIsDisplayed()

        // Switch state to SSTV image mode and verify image progress without FT8 filters
        compose.runOnIdle {
            receptionState.value = receptionState.value.copy(activeModeId = sstvId)
        }
        compose.onNodeWithText("320 × 256").assertIsDisplayed()

        compose.runOnIdle {
            receptionState.value = receptionState.value.copy(activeModeId = ReceptionModeId.NONE)
        }
        text(R.string.select_mode_first).assertIsDisplayed()
        compose.onNodeWithText("320 × 256").assertDoesNotExist()
        compose.onNodeWithText("CQ JA1ABC PM95").assertDoesNotExist()
        compose.onNodeWithTag("decode_filter_ALL").assertDoesNotExist()
        text(R.string.cycle_even_generic).assertDoesNotExist()
        icon(R.string.search_decodes).assertDoesNotExist()
    }
}
