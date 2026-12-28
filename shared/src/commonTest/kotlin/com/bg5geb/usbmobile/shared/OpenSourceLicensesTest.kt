package com.bg5geb.usbmobile.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OpenSourceLicensesTest {
    @Test
    fun listsPlatformComponentsUnderApache2() {
        assertEquals(
            listOf("AndroidX", "Jetpack Compose", "Kotlin", "kotlinx.coroutines", "Ktor"),
            OpenSourceLicenses.androidComponents.map { it.name },
        )
        assertEquals(
            listOf("Kotlin", "kotlinx.coroutines", "Ktor"),
            OpenSourceLicenses.iosComponents.map { it.name },
        )
        assertTrue(OpenSourceLicenses.androidComponents.all { it.license == OpenSourceLicenses.apache2Name })
        assertTrue(OpenSourceLicenses.iosComponents.all { it.license == OpenSourceLicenses.apache2Name })
    }

    @Test
    fun includesFullApache2Terms() {
        assertTrue(OpenSourceLicenses.apache2Text.startsWith("Apache License\nVersion 2.0"))
        assertTrue(OpenSourceLicenses.apache2Text.contains("END OF TERMS AND CONDITIONS"))
    }
}
