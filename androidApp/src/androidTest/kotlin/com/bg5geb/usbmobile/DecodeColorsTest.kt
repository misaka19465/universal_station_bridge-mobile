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
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.lifecycle.ViewModelProvider
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.ft8.Ft8Message
import com.bg5geb.usbmobile.shared.log.QsoLogSession
import com.bg5geb.usbmobile.shared.log.QsoWorkedIndex
import com.bg5geb.usbmobile.shared.radio.RigFrequencyState
import com.bg5geb.usbmobile.shared.reception.DecodeColorRule
import com.bg5geb.usbmobile.shared.reception.Ft8SlotRecord
import com.bg5geb.usbmobile.shared.reception.ReceptionState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DecodeColorsTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

    @Test
    fun switchesAndSwatchesSaveIndependently() {
        val store = compose.activity.getSharedPreferences("color_test", Context.MODE_PRIVATE)
        store.edit().clear().commit()
        compose.activityRule.scenario.onActivity { activity ->
            val prefs = AppPreferences(store)
            val logbook = ViewModelProvider(activity)[LogbookViewModel::class.java]
            activity.setContent { MaterialTheme { SettingsScreen(prefs, logbook) } }
        }
        text(R.string.message_colors).performScrollTo().performClick()
        text(R.string.color_my_call).assertIsOn().performClick().assertIsOff()
        val name = compose.activity.getString(R.string.color_my_call)
        fun swatch(hex: String) = compose.onNodeWithContentDescription(
            compose.activity.getString(R.string.color_edit, name, hex)
        )
        swatch("FF0000").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("#123456")
        text(R.string.save).performClick()
        swatch("123456").assertIsDisplayed()
        text(R.string.dark_theme).performClick()
        swatch("BF0000").assertIsDisplayed()
        text(R.string.color_my_call).assertIsOff()
        text(R.string.color_sign_off).performScrollTo().assertIsOn().performClick().assertIsOff()
        text(R.string.color_standard).performScrollTo().assertIsOff().performClick()
        text(R.string.color_marker).performScrollTo().assertIsOff().performClick().assertIsOn()
        text(R.string.color_standard).assertIsOff()
        text(R.string.color_strike).performScrollTo().assertIsOn().performClick()
        val saved = AppPreferences(store).decodeColors
        assertFalse(saved.signOffAsCq)
        assertTrue(saved.markStandard)
        assertFalse(saved.strikeWorked)
        assertFalse(saved.enabled(DecodeColorRule.MY_CALL))
        assertEquals(0x123456, saved.rgb(DecodeColorRule.MY_CALL, false))
        assertEquals(0xBF0000, saved.rgb(DecodeColorRule.MY_CALL, true))

        text(R.string.color_reset).performScrollTo().performClick()
        text(R.string.cancel).performClick()
        assertEquals(saved.encoded, AppPreferences(store).decodeColors.encoded)
        text(R.string.color_reset).performClick()
        compose.onNode(hasText(compose.activity.getString(R.string.color_reset)) and hasAnyAncestor(isDialog()))
            .performClick()
        assertEquals("", AppPreferences(store).decodeColors.encoded)
        text(R.string.color_my_call).performScrollTo().assertIsOn()
    }

    @Test
    fun highlightFillsTheClickableRowWhileOnlyTheMessageIsStruckThrough() {
        val store = compose.activity.getSharedPreferences("color_rows", Context.MODE_PRIVATE)
        store.edit().clear().commit()
        val prefs = AppPreferences(store).apply { callsign = "BG5GEB" }
        val index = mutableStateOf<QsoWorkedIndex?>(null)
        val dark = mutableStateOf(false)
        fun message(to: String, from: String, extra: String, snr: Int, hz: Int) =
            Ft8Message(callsignTo = to, callsignFrom = from, extraInfo = extra, snr = snr, freqHz = hz.toFloat())
        val messages = listOf(
            message("CQ", "JA1ABC", "PM95", -5, 1200),
            message("BG5GEB", "K1XYZ", "-10", -10, 1430),
            message("CQ", "JA1DEF", "PM94", 2, 650),
            message("W1AW", "VK2ZZZ", "R-06", -18, 2048),
            message("CQ", "DL1AB", "JO31", -2, 2284),
            message("BG5GEB", "JA1ABC", "RR73", -8, 1500),
            message("W1AW", "JA1XYZ", "73", -6, 1100),
        )
        val state = ReceptionState(ft8Slots = listOf(Ft8SlotRecord(15_000L, messages, sequenceId = 1)))
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                MaterialTheme(colorScheme = if (dark.value) darkColorScheme() else lightColorScheme()) {
                    androidx.compose.material3.Surface {
                        DecodeScreen(
                            SessionState(connection = Connection.CONNECTED), state, prefs, null, {},
                            RigFrequencyState(effectiveFreqHz = 14_074_000), {}, index.value,
                        )
                    }
                }
            }
        }

        val worked = "CQ JA1ABC PM95"
        val mine = "BG5GEB K1XYZ -10"
        assertEquals(TextDecoration.None, style(worked).textDecoration)
        val log = QsoLogSession(":memory:")
        try {
            runBlocking {
                log.importAdiText("""
                    <CALL:6>JA1ABC<QSO_DATE:8>20261229<TIME_ON:6>120000<BAND:3>20m<MODE:3>FT8<EOR>
                    <CALL:5>DL1AB<QSO_DATE:8>20261229<TIME_ON:6>121000<BAND:3>40m<MODE:3>FT8<EOR>
                """.trimIndent())
            }
            compose.runOnIdle { index.value = log.currentState.workedIndex }
            assertEquals(TextDecoration.LineThrough, style(worked).textDecoration)
            assertEquals(Color.Red, style(mine).color)
            assertEquals(Color.Red, style("1430").color)
            assertFalse(style("1200").textDecoration == TextDecoration.LineThrough)
            assertFullRowBackground(mine, Color(0xFFC000C0))
            assertFullRowBackground("W1AW JA1XYZ 73", Color(0xFFA0A030))
            compose.runOnIdle { dark.value = true }
            assertEquals(Color(0xFFBF0000), style(mine).color)
            assertFullRowBackground(mine, Color(0xFF800080))
            compose.runOnIdle {
                prefs.decodeColors = prefs.decodeColors.withStrikeWorked(false)
                    .withEnabled(DecodeColorRule.WORKED, true)
                    .withEnabled(DecodeColorRule.STANDARD, true)
            }
            assertEquals(TextDecoration.None, style(worked).textDecoration)
            assertFullRowBackground(worked, Color(0xFF00BF00))
            assertFullRowBackground("W1AW VK2ZZZ R-06", Color(0xFF800080))
            compose.runOnIdle { prefs.decodeColors = prefs.decodeColors.withInvertColors(true) }
            assertFullRowBackground(mine, Color(0xFFBF0000))
            assertEquals(Color(0xFF800080), style("1430").color)
        } finally {
            log.close()
        }
    }

    private fun assertFullRowBackground(message: String, expected: Color) {
        val row = compose.onNode(hasText(message) and hasClickAction()).captureToImage().toPixelMap()
        for (x in listOf(1, row.width - 2)) {
            for (y in listOf(1, row.height / 2, row.height - 2)) {
                assertEquals("$message ($x, $y)", expected.toArgb(), row[x, y].toArgb())
            }
        }
    }

    private fun style(message: String): TextStyle {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(message, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(results)) }
        return results.single().layoutInput.style
    }
}
