package com.bg5geb.usbmobile.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AppLocalesTest {
    @Test
    fun fallbackHasResourcesAndTagsAreUnique() {
        val tags = AppLocales.supported
        assertTrue(AppLocales.fallback in tags)
        assertEquals(tags.size, tags.distinctBy { it.lowercase() }.size)
    }
}
