package com.trimail.domain

import com.trimail.domain.util.OtpExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OtpExtractorTest {
    @Test fun fedexPasscode() = assertEquals(
        "738258",
        OtpExtractor.find(
            "View your one-time passcode",
            "Do not share this passcode with anyone. Hi. Here’s your one-time passcode. This code will expire in 10 minutes. Keep it safe and do not share. 738258 Why you’ve received this email",
        ),
    )

    @Test fun labeledCode() = assertEquals("482913", OtpExtractor.find("Sign in to Example", "Your verification code is 482913. It expires in 5 minutes."))
    @Test fun googleStyle() = assertEquals("123456", OtpExtractor.find("G-123456 is your Google verification code", ""))
    @Test fun spacedCode() = assertEquals("381902", OtpExtractor.find("Your login code", "Enter 381 902 to finish signing in."))
    @Test fun letterCode() = assertEquals("K7Q2XP", OtpExtractor.find("Confirm your email", "Your confirmation code: K7Q2XP"))
    @Test fun ignoresYearAndMinutes() = assertEquals("5521", OtpExtractor.find("Security code", "© 2026 Bank. Code 5521 expires in 15 minutes."))
    @Test fun noCodeInReceipt() = assertNull(OtpExtractor.find("Your order #4821", "Thanks for your order of \$45.20 placed on 11/28/2026."))
    @Test fun noPromoCode() = assertNull(OtpExtractor.find("20% off this weekend", "Use promo code SAVE20 at checkout. Order 123456 ships soon."))
}
