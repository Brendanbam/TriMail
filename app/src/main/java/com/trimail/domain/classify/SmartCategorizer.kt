package com.trimail.domain.classify

import com.trimail.domain.model.Category

data class ClassifierInput(
    val fromEmail: String,
    val fromName: String,
    val subject: String,
    val body: String,
    val hasListUnsubscribe: Boolean,
    /** Precedence: bulk/list, List-Id, or similar mass-mail headers present. */
    val isBulk: Boolean,
    /** Provider hint, e.g. Gmail's CATEGORY_PROMOTIONS / CATEGORY_PERSONAL label. */
    val providerHint: String? = null,
    val hasTrackingNumber: Boolean = false,
)

/**
 * On-device, rule-based + weighted-keyword classifier. Each bucket accumulates a score from
 * phrase hits (subject hits count double), sender heuristics, and mail headers; the
 * highest-scoring bucket over its threshold wins, with Primary as the fallback.
 */
object SmartCategorizer {

    private val receiptTerms = mapOf(
        "order confirmation" to 4, "thank you for your order" to 5, "thanks for your order" to 5,
        "your order" to 3, "order #" to 3, "order number" to 3, "order no" to 3, "receipt" to 3,
        "has shipped" to 5, "have shipped" to 5, "shipped" to 2, "shipping confirmation" to 5,
        "out for delivery" to 5, "was delivered" to 4, "delivered" to 2, "tracking number" to 5,
        "track your package" to 5, "track package" to 4, "shipment" to 3, "estimated delivery" to 4,
        "arriving" to 2, "invoice" to 2, "purchase" to 2, "refund" to 3, "return label" to 3,
        "your package" to 4, "pickup" to 1, "payment received" to 3, "you paid" to 3,
    )

    private val billTerms = mapOf(
        "statement is ready" to 5, "statement is available" to 5, "e-statement" to 4, "estatement" to 4,
        "statement" to 2, "payment due" to 5, "due date" to 4, "amount due" to 5, "minimum payment" to 5,
        "balance due" to 5, "past due" to 5, "autopay" to 4, "auto-pay" to 4, "automatic payment" to 4,
        "renewal" to 3, "renews" to 4, "will renew" to 4, "subscription" to 3, "your bill" to 5,
        "bill is ready" to 5, "billing" to 2, "will be charged" to 4, "payment reminder" to 5,
        "membership" to 1, "premium" to 1, "plan" to 1, "utility" to 2, "insurance" to 2,
        "policy" to 1, "upcoming payment" to 4, "scheduled payment" to 4,
    )

    private val promoTerms = mapOf(
        "unsubscribe" to 3, "% off" to 4, "percent off" to 3, "sale" to 2, "deal" to 2, "deals" to 2,
        "newsletter" to 4, "limited time" to 3, "shop now" to 4, "exclusive" to 1, "offer" to 2,
        "promo" to 3, "coupon" to 3, "free shipping" to 2, "digest" to 3, "view in browser" to 3,
        "view this email in your browser" to 4, "don't miss" to 2, "new arrivals" to 3, "webinar" to 2,
        "black friday" to 4, "cyber monday" to 4, "flash sale" to 4, "save up to" to 4, "% off" to 3,
        "manage preferences" to 3, "email preferences" to 3, "this week in" to 2, "top stories" to 3,
    )

    private val personalTerms = listOf(
        "hey ", "hi ", "hello ", "thanks,", "thank you,", "let me know", "talk soon", "see you",
        "can you", "could you", "would you", "are you", "what do you think", "love,", "cheers",
    )

    private val automatedSender = Regex(
        "^(no-?reply|do-?not-?reply|donotreply|notifications?|notify|alerts?|mailer|mailer-daemon|news|" +
            "newsletter|info|marketing|deals|offers|promo(tions)?|hello|updates?|support|team|billing|" +
            "orders?|receipts?|shipping|account|accounts|service|customerservice|auto-?confirm|store)" +
            "([+._-].*)?@",
        RegexOption.IGNORE_CASE,
    )

    fun isAutomatedSender(email: String): Boolean = automatedSender.containsMatchIn(email.trim())

    fun classify(input: ClassifierInput): Category {
        val subject = input.subject.lowercase()
        val body = input.body.take(4000).lowercase()

        fun score(terms: Map<String, Int>): Int = terms.entries.sumOf { (term, w) ->
            (if (subject.contains(term)) w * 2 else 0) + (if (body.contains(term)) w else 0)
        }

        var receipts = score(receiptTerms) + if (input.hasTrackingNumber) 6 else 0
        var bills = score(billTerms)
        var promos = score(promoTerms)
        var personal = 0

        val automated = isAutomatedSender(input.fromEmail)
        val bulk = input.isBulk || input.hasListUnsubscribe

        if (bulk) promos += 3
        if (!bulk && !automated) personal += 5
        if (subject.startsWith("re:") || subject.startsWith("fwd:") || subject.startsWith("fw:")) personal += 3
        if (personalTerms.any { body.take(600).contains(it) }) personal += 2
        if (body.length < 1500 && !bulk) personal += 1
        if (automated) personal -= 3

        when (input.providerHint) {
            "CATEGORY_PROMOTIONS" -> promos += 5
            "CATEGORY_SOCIAL", "CATEGORY_FORUMS" -> promos += 4
            "CATEGORY_PERSONAL" -> personal += 3
            "CATEGORY_UPDATES" -> { receipts += 1; bills += 1 }
        }

        // Transactional mail with an unsubscribe footer shouldn't be dumped into promos.
        if (receipts >= 8) promos -= 3
        if (bills >= 8) promos -= 3

        val best = listOf(
            Category.RECEIPTS to receipts.takeIf { it >= 6 },
            Category.BILLS to bills.takeIf { it >= 6 },
            Category.NEWSLETTERS to promos.takeIf { it >= 6 || (bulk && automated && personal < 4) },
        ).mapNotNull { (c, s) -> s?.let { c to it } }.maxByOrNull { it.second }

        return when {
            // A genuine human conversation beats keyword noise.
            personal >= 8 && !bulk -> Category.PRIMARY
            best != null -> best.first
            bulk -> Category.NEWSLETTERS
            else -> Category.PRIMARY
        }
    }
}
