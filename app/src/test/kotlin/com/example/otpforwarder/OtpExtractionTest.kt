package com.example.otpforwarder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtpExtractionTest {

    @Test
    fun extractsStandardEdistrictOtp() {
        val msg = "OTP for Authentication is : 240833 --eDistrict UP"
        assertEquals("240833", OtpDispatcher.extractOtp(msg))
    }

    @Test
    fun extractsOtpWithLongerPhraseBetweenKeywordAndCode() {
        val msg = "Your OTP for eDistrict UP portal login is 482910. Valid for 10 mins."
        assertEquals("482910", OtpDispatcher.extractOtp(msg))
    }

    @Test
    fun extractsOtpWhenDigitsAppearBeforeKeyword() {
        val msg = "482910 is your OTP for Aadhaar verification. Do not share."
        assertEquals("482910", OtpDispatcher.extractOtp(msg))
    }

    @Test
    fun extractsOtpIgnoringEarlierDateAndCurrency() {
        val msg = "On 13-12-2026 Rs. 1500 debited from A/c XX4321. Use 839201 as OTP."
        assertEquals("839201", OtpDispatcher.extractOtp(msg))
    }

    @Test
    fun extractsHyphenatedAndGoogleStyleOtp() {
        assertEquals("739201", OtpDispatcher.extractOtp("Use verification code 739-201 to sign in"))
        assertEquals("582910", OtpDispatcher.extractOtp("G-582910 is your Google verification code."))
    }

    @Test
    fun returnsNullForSummaryMessagesWithoutOtp() {
        assertNull(OtpDispatcher.extractOtp("2 new messages"))
        assertNull(OtpDispatcher.extractOtp("Checking for new messages"))
    }

    @Test
    fun sanitizesBotTokenPrefix() {
        assertEquals(
            "8680515171:AAFAV9QowNvEJxl42mcFtMUhXhN6BuqPVSk",
            TelegramHelper.sanitizeBotToken("  bot8680515171:AAFAV9QowNvEJxl42mcFtMUhXhN6BuqPVSk  ")
        )
        assertEquals(
            "8680515171:AAFAV9QowNvEJxl42mcFtMUhXhN6BuqPVSk",
            TelegramHelper.sanitizeBotToken("8680515171:AAFAV9QowNvEJxl42mcFtMUhXhN6BuqPVSk")
        )
    }

    @Test
    fun keywordMatchingIgnoresGenericNoiseWithoutDigits() {
        val defaults = KeywordManager.DEFAULT_KEYWORDS
        assertFalse(KeywordManager.matches(defaults, "Messages", "Checking verification status"))
        assertFalse(KeywordManager.matches(defaults, "Autofill", "Tap to copy code"))
        assertTrue(KeywordManager.matches(defaults, "AD-UPEGOV-S", "OTP for Authentication is : 240833 --eDistrict UP"))
        assertTrue(KeywordManager.matches(defaults, "VM-HDFCBK", "Your verification PIN is 918273"))
    }
}
