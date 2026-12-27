package com.bg5geb.usbmobile

import android.app.LocaleConfig
import android.content.res.Configuration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.test.filters.SdkSuppress
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import com.bg5geb.usbmobile.shared.AppLocales

class MainActivityTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun startsWithHotspotInstructionsAndNoDeviceReadings() {
        compose.onRoot().assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.app_name)).assertIsDisplayed()
        for (label in listOf(R.string.connect, R.string.join_wifi, R.string.wifi_settings, R.string.wifi_offline)) {
            compose.onNodeWithText(compose.activity.getString(label), useUnmergedTree = true).assertExists()
        }
        compose.onNodeWithText(compose.activity.getString(R.string.device_status)).assertDoesNotExist()
        compose.onNodeWithText(compose.activity.getString(R.string.model_preset)).assertDoesNotExist()
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun systemLanguageListMatchesSharedLocales() {
        val locales = LocaleConfig(compose.activity).supportedLocales
        assertEquals(AppLocales.supported.toSet(), locales?.toLanguageTags()?.split(',')?.toSet())
    }

    @Test
    fun resolvesSimplifiedChineseAndFallsBackToDefault() {
        val defaultHelp = connectionHelp(AppLocales.fallback)
        assertNotEquals(defaultHelp, connectionHelp("zh-CN"))
        assertEquals(connectionHelp("zh-Hans"), connectionHelp("zh-CN"))
        assertEquals(defaultHelp, connectionHelp("fr-FR"))
    }

    private fun connectionHelp(tag: String): String {
        val activity = compose.activity
        val config = Configuration(activity.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        }
        val context = activity.createConfigurationContext(config)
        assertEquals("USB Mobile", context.getString(activity.applicationInfo.labelRes))
        return context.getString(R.string.join_wifi)
    }
}
