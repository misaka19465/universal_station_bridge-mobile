package com.bg5geb.usbmobile.shared

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class OpenSourceLicensesTest {
    @Test
    fun listsPlatformComponentsWithLicenses() {
        assertEquals(
            listOf("AndroidX", "Jetpack Compose", "Kotlin", "kotlinx.coroutines", "Ktor", "FT8AF", "ft8_lib", "KISS FFT"),
            OpenSourceLicenses.androidComponents.map { it.name },
        )
        assertEquals(
            listOf("Kotlin", "kotlinx.coroutines", "Ktor", "FT8AF", "ft8_lib", "KISS FFT"),
            OpenSourceLicenses.iosComponents.map { it.name },
        )
        val byName = OpenSourceLicenses.sharedComponents.associate { it.name to it.license }
        assertEquals(OpenSourceLicenses.apache2Name, byName["Kotlin"])
        assertEquals(OpenSourceLicenses.mitName, byName["FT8AF"])
        assertEquals(OpenSourceLicenses.mitName, byName["ft8_lib"])
        assertEquals(OpenSourceLicenses.bsd3Name, byName["KISS FFT"])
    }

    @Test
    fun includesAllLicenseDocuments() {
        assertEquals(4, OpenSourceLicenses.licenseDocuments.size)
        assertTrue(OpenSourceLicenses.apache2Text.startsWith("Apache License\nVersion 2.0"))
        assertTrue(OpenSourceLicenses.apache2Text.contains("END OF TERMS AND CONDITIONS"))
        assertTrue(OpenSourceLicenses.ft8afLicenseText.contains("Copyright (c) 2023 BG7YOZ"))
        assertTrue(OpenSourceLicenses.ft8LibLicenseText.contains("Copyright (c) 2018 Kārlis Goba"))
        assertTrue(OpenSourceLicenses.kissFftLicenseText.contains("Mark Borgerding"))
    }
}
