package com.bg5geb.usbmobile

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import com.bg5geb.usbmobile.shared.AppLocales

class LanguageTagTest {
    @Test
    fun languageTagsRoundTripWithoutLosingScriptOrRegion() {
        AppLocales.supported.forEach { tag ->
            val locale = Locale.Builder().setLanguageTag(tag).build()
            assertEquals(tag, locale.toLanguageTag())
        }
    }
}
