package com.mitrachat.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmsAddressTest {
    @Test
    fun matchesSameNumberWithFormattingDifferences() {
        assertTrue(sameSmsAddress("+91 98765-43210", "9876543210"))
    }

    @Test
    fun matchesIndianNationalNumberWithLeadingZero() {
        assertTrue(sameSmsAddress("09876543210", "+91 98765 43210"))
    }

    @Test
    fun matchesExactShortCodes() {
        assertTrue(sameSmsAddress("12345", "12-345"))
    }

    @Test
    fun rejectsDifferentNumbers() {
        assertFalse(sameSmsAddress("9876543210", "9876543211"))
    }

    @Test
    fun rejectsBlankNumbers() {
        assertFalse(sameSmsAddress("", "+91"))
        assertFalse(sameSmsAddress("   ", "9876543210"))
    }

    @Test
    fun doesNotTreatUnrecognizedCountryFormatsAsIndianNationalNumbers() {
        assertFalse(sameSmsAddress("12345678901", "2345678901"))
    }
}
