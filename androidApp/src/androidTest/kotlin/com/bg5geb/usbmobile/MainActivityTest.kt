package com.bg5geb.usbmobile

import android.app.LocaleConfig
import android.content.res.Configuration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
    fun launchesComposeRoot() {
        compose.onRoot().assertIsDisplayed()
    }

    @Test
    @SdkSuppress(minSdkVersion = 33)
    fun systemLanguageListMatchesSharedLocales() {
        val locales = LocaleConfig(compose.activity).supportedLocales
        assertEquals(AppLocales.supported.toSet(), locales?.toLanguageTags()?.split(',')?.toSet())
    }

    @Test
    fun resolvesSimplifiedChineseAndFallsBackToDefault() {
        val defaultName = appName(AppLocales.fallback)
        assertNotEquals(defaultName, appName("zh-CN"))
        assertEquals(appName("zh-Hans"), appName("zh-CN"))
        assertEquals(defaultName, appName("fr-FR"))
    }

    private fun appName(tag: String): String {
        val activity = compose.activity
        val config = Configuration(activity.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(tag))
        }
        return activity.createConfigurationContext(config).getString(activity.applicationInfo.labelRes)
    }
}
