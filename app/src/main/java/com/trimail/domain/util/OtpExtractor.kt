package com.trimail.domain.util

/**
 * Finds a one-time / verification code in an email ("Your code is 738258", "G-123456",
 * "passcode: 4821-9930"). Returns null unless the email clearly talks about a sign-in code,
 * so order numbers, prices and promo codes aren't mistaken for one.
 */
object OtpExtractor {

    private val KEYWORDS = Regex(
        "(?i)(pass\\s?code|one[- ]time|\\botp\\b|verification|verify|security code|log[- ]?in code|sign[- ]?in code|" +
            "confirmation code|authenticat|\\b2fa\\b|two[- ]factor|two[- ]step|access code|\\bpin\\b|your code|code is|code:|" +
            "código|code de vérification|bestätigungscode)",
    )
    private val PROMO = Regex("(?i)(promo|coupon|discount|% off|voucher|gift card)")

    /** "code is X", "code: X", "passcode X" — the strongest signal, allows letters too. */
    private val LABELED = Regex(
        "(?i)(?:pass\\s?code|\\botp\\b|\\bcode|\\bpin)(?:\\s+is)?\\s*[:：-]?\\s*([A-Z0-9]{3,4}[- ]?[A-Z0-9]{2,6})\\b",
    )

    /** Bare digit runs: 4–8 digits, or 3+3 / 4+4 split by a space or dash. */
    private val DIGITS = Regex("(?<![\\d.,:/$€£#])(\\d{3,4}[ -]\\d{3,4}|\\d{4,8})(?![\\d%]|[.,:/]\\d)")

    private val NOT_CODE_AFTER = Regex("(?i)^\\s*(minutes?|mins?|hours?|days?|seconds?|years?|%|dollars?|usd|points?|miles?)\\b")

    fun find(subject: String, body: String): String? {
        val text = (subject + "\n" + body).take(4000)
        if (!KEYWORDS.containsMatchIn(text)) return null
        if (PROMO.containsMatchIn(text) && !Regex("(?i)(verification|one[- ]time|pass\\s?code|\\botp\\b|sign[- ]?in|log[- ]?in)").containsMatchIn(text)) return null

        LABELED.findAll(text).forEach { m ->
            val raw = m.groupValues[1]
            if (raw.any { it.isDigit() } && !isNoise(raw, text, m.range.last + 1)) return clean(raw)
        }

        val keywordAt = KEYWORDS.findAll(text).map { it.range.first }.toList()
        return DIGITS.findAll(text)
            .map { it.value to it.range }
            .filterNot { (v, r) -> isNoise(v, text, r.last + 1) }
            .minByOrNull { (v, r) ->
                val distance = keywordAt.minOf { kotlin.math.abs(it - r.first) }
                val digits = v.count(Char::isDigit)
                distance - (if (digits == 6) 60 else 0) - (if (digits in 5..8) 20 else 0)
            }
            ?.first?.let(::clean)
    }

    private fun isNoise(value: String, text: String, end: Int): Boolean {
        val digits = value.filter(Char::isDigit)
        if (digits.length == 4 && digits.toInt() in 1900..2099) return true // a year
        if (NOT_CODE_AFTER.containsMatchIn(text.substring(end.coerceAtMost(text.length)))) return true
        return false
    }

    /** Copy the code without the spacer: "738 258" -> "738258". Letter codes keep their dash. */
    private fun clean(raw: String): String =
        if (raw.all { it.isDigit() || it == ' ' || it == '-' }) raw.filter(Char::isDigit) else raw.replace(" ", "")
}
