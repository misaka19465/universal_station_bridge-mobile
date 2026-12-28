package com.bg5geb.usbmobile

import android.content.Context
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.ViewModelProvider
import com.bg5geb.usbmobile.shared.bridge.ConfigNumber
import com.bg5geb.usbmobile.shared.bridge.Connection
import com.bg5geb.usbmobile.shared.bridge.Dac
import com.bg5geb.usbmobile.shared.bridge.RadioModel
import com.bg5geb.usbmobile.shared.bridge.Rs232
import com.bg5geb.usbmobile.shared.bridge.SessionState
import com.bg5geb.usbmobile.shared.bridge.TargetKind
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
        text(R.string.go_device).performScrollTo().performClick()
        tab(R.string.device).assertIsSelected()
        tab(R.string.decode).performClick()
        text(R.string.mode).performClick()
        val ft8 = compose.activity.getString(R.string.mode_period, "FT8", 15)
        compose.onNode(hasText(ft8) and isSelectable()).assertIsSelected().performClick()
        text(R.string.go_device).performScrollTo().performClick()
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
    fun successfulConnectionOnlyReturnsToAnExplicitSource() {
        val state = mutableStateOf(SessionState())
        compose.activityRule.scenario.onActivity { activity ->
            val preferences = AppPreferences(activity.getSharedPreferences("test", Context.MODE_PRIVATE))
            val session = ViewModelProvider(activity)[DeviceViewModel::class.java].session
            activity.setContent {
                StationBridgeApp(state.value, preferences, false, connect = {
                    state.value = SessionState(connection = Connection.CONNECTED)
                }, disconnect = { state.value = SessionState() }, session = session)
            }
        }
        tab(R.string.decode).performClick()
        text(R.string.go_device).performScrollTo().performClick()
        icon(R.string.connect).performScrollTo().performClick()
        tab(R.string.decode).assertIsSelected()
        tab(R.string.device).performClick()
        icon(R.string.disconnect).performScrollTo().performClick()
        tab(R.string.spectrum).performClick()
        text(R.string.go_device).performScrollTo().performClick()
        tab(R.string.settings).performClick()
        tab(R.string.device).performClick()
        icon(R.string.connect).performScrollTo().performClick()
        tab(R.string.device).assertIsSelected()
    }

    @Test
    fun modelChoiceIsInlineAndOnlySendsChangesFromTheDeviceList() {
        val direct = RadioModel(
            12, 14, TargetKind.SLOT_UART, TargetKind.NONE, Dac.MIC, 3, Rs232.GENERAL, 2, true, listOf(4800),
        )
        val submitted = mutableListOf<Int>()
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                ModelChoice(direct, listOf(direct, direct.copy(id = 13))) { submitted.add(it) }
            }
        }
        text(R.string.switch_notice).assertDoesNotExist()
        text(R.string.radio_model).performClick()
        compose.onNode(isDialog()).assertDoesNotExist()
        text(R.string.switch_notice).assertExists()
        text(R.string.aux_audio).assertDoesNotExist()
        compose.onNode(hasText(compose.activity.getString(R.string.ts50_direct)) and isSelectable())
            .assertIsSelected().performClick()
        compose.runOnIdle { assertEquals(emptyList<Int>(), submitted) }
        text(R.string.radio_model).performClick()
        text(R.string.ts50_adapter).performClick()
        text(R.string.switch_notice).assertDoesNotExist()
        compose.runOnIdle { assertEquals(listOf(13), submitted) }
    }

    @Test
    fun inlineNumbersDropIncompleteInputAndReflectDiscardedEdits() {
        val speed = mutableStateOf(20)
        compose.activityRule.scenario.onActivity { activity ->
            activity.setContent {
                val value = speed.value.toString()
                InlineNumber(R.string.speed, value, value, activity.getString(R.string.speed_help),
                    parse = ConfigNumber.WPM::parse) { speed.value = it }
            }
        }
        text(R.string.speed).performClick()
        val editor = compose.onNode(hasSetTextAction())
        editor.performTextReplacement("6")
        compose.runOnIdle { assertEquals(6, speed.value) }
        editor.performTextReplacement("61")
        text(R.string.done).assertIsNotEnabled()
        compose.runOnIdle { assertEquals(20, speed.value) }
        editor.performTextReplacement("26")
        compose.runOnIdle {
            assertEquals(26, speed.value)
            speed.value = 20
        }
        editor.assertDoesNotExist()
        compose.onNodeWithText("20").assertExists()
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
            text(R.string.reduce_noise).assertDoesNotExist()
            text(R.string.mark_messages).assertDoesNotExist()
            compose.activityRule.scenario.recreate()
            tab(R.string.spectrum).assertIsSelected()
            tab(R.string.settings).performClick()
            text(R.string.dark_theme).performScrollTo().assertIsDisplayed()
            text(R.string.keep_awake).assertIsOn()
            text(R.string.reduce_noise).assertIsOn()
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
                spectrumWidth = original.spectrumWidth
            }
        }
    }
}
