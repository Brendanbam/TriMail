package com.trimail.domain.classify

import com.trimail.domain.model.PackageStatus
import com.trimail.domain.model.TrackingInfo
import com.trimail.domain.model.RuleMatch
import com.trimail.domain.model.SenderRule
import java.net.URI
import java.net.URLDecoder

/** Package tracking numbers + bill due dates / amounts. */
object PackageBillExtractor {

    private val shippingContext = listOf(
        "track", "shipped", "shipment", "delivery", "package", "carrier", "out for delivery", "parcel",
    )

    private data class Pattern(val carrier: String, val regex: Regex, val needsWord: String? = null, val url: (String) -> String)

    private val patterns = listOf(
        Pattern("UPS", Regex("\\b1Z[0-9A-Z]{16}\\b")) { "https://www.ups.com/track?tracknum=$it" },
        Pattern("Amazon", Regex("\\bTBA\\d{12}\\b")) { "https://track.amazon.com/tracking/$it" },
        Pattern("USPS", Regex("\\b(?:9[2345]\\d{18,20}|[A-Z]{2}\\d{9}US)\\b")) {
            "https://tools.usps.com/go/TrackConfirmAction?tLabels=$it"
        },
        Pattern("FedEx", Regex("\\b(?:\\d{12}|\\d{15}|\\d{20})\\b"), needsWord = "fedex") {
            "https://www.fedex.com/fedextrack/?trknbr=$it"
        },
        Pattern("DHL", Regex("\\b\\d{10,11}\\b"), needsWord = "dhl") {
            "https://www.dhl.com/us-en/home/tracking/tracking-express.html?submit=1&tracking-id=$it"
        },
        Pattern("OnTrac", Regex("\\b[CD]\\d{14}\\b"), needsWord = "ontrac") {
            "https://www.ontrac.com/tracking/?number=$it"
        },
    )

    fun tracking(subject: String, body: String): List<TrackingInfo> {
        val text = "$subject\n$body"
        val lower = text.lowercase()
        if (shippingContext.none { lower.contains(it) }) return emptyList()
        val found = LinkedHashMap<String, TrackingInfo>()
        for (p in patterns) {
            if (p.needsWord != null && !lower.contains(p.needsWord)) continue
            p.regex.findAll(text).forEach { m ->
                val n = m.value
                if (n !in found) found[n] = TrackingInfo(p.carrier, n, p.url(n))
            }
        }
        if (found.isEmpty()) return emptyList()
        val info = ShipmentStatus.read(subject, body)
        return found.values.take(5).map { it.copy(status = info.status, location = info.location, eta = info.eta) }
    }

    private fun clean(s: String?) = s?.replace(Regex("[|;]"), " ")?.trim().orEmpty()

    /** carrier|number|url|status|location|eta  (older rows have only the first three). */
    fun encodeTracking(list: List<TrackingInfo>): String? =
        if (list.isEmpty()) null else list.joinToString(";") {
            "${it.carrier}|${it.number}|${it.url}|${it.status?.name.orEmpty()}|${clean(it.location)}|${clean(it.eta)}"
        }

    fun decodeTracking(raw: String?): List<TrackingInfo> =
        raw?.split(";")?.mapNotNull { e ->
            val p = e.split("|")
            if (p.size < 3) return@mapNotNull null
            TrackingInfo(
                p[0], p[1], p[2],
                status = p.getOrNull(3)?.takeIf { it.isNotEmpty() }?.let { runCatching { PackageStatus.valueOf(it) }.getOrNull() },
                location = p.getOrNull(4)?.takeIf { it.isNotBlank() },
                eta = p.getOrNull(5)?.takeIf { it.isNotBlank() },
            )
        }.orEmpty()

    private const val MONTH = "(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\.?"
    private val dueDateRegex = Regex(
        "(?:due(?: date)?|payment due|due on|due by|pay by|renews on|renewal date|will renew on|will be charged on)" +
            "\\s*(?:on|is|:)?\\s*((?:$MONTH)\\s+\\d{1,2}(?:st|nd|rd|th)?,?\\s*(?:\\d{4})?|\\d{1,2}/\\d{1,2}(?:/\\d{2,4})?|\\d{4}-\\d{2}-\\d{2})",
        RegexOption.IGNORE_CASE,
    )
    private val amountContext = Regex(
        "(?:amount due|total due|balance due|minimum payment(?: due)?|statement balance|new balance|payment of|" +
            "amount of|total|will be charged|charge of)[^$\\n]{0,40}(\\$\\s?[\\d,]+(?:\\.\\d{2})?)",
        RegexOption.IGNORE_CASE,
    )
    private val anyAmount = Regex("\\$\\s?[\\d,]+\\.\\d{2}")

    fun dueDate(subject: String, body: String): String? =
        dueDateRegex.find("$subject\n$body")?.groupValues?.get(1)?.trim()?.trimEnd(',')

    fun amount(subject: String, body: String): String? {
        val text = "$subject\n$body"
        return (amountContext.find(text)?.groupValues?.get(1) ?: anyAmount.find(text)?.value)
            ?.replace(" ", "")
    }
}

object RulesEngine {
    fun matches(rule: SenderRule, fromEmail: String): Boolean {
        if (!rule.enabled) return false
        val email = fromEmail.trim().lowercase()
        val pattern = rule.pattern.trim().lowercase().removePrefix("@")
        if (pattern.isEmpty()) return false
        return when (rule.match) {
            RuleMatch.SENDER -> email == pattern
            RuleMatch.DOMAIN -> {
                val domain = email.substringAfter('@', "")
                domain == pattern || domain.endsWith(".$pattern")
            }
        }
    }
}

data class UnsubscribeOptions(val mailto: String?, val mailtoSubject: String?, val url: String?, val oneClick: Boolean)

/** Parses RFC 2369 List-Unsubscribe and RFC 8058 List-Unsubscribe-Post headers. */
object UnsubscribeParser {
    private val domainLabel = Regex("[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?")
    private val localPart = Regex("[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+(?:\\.[A-Za-z0-9!#$%&'*+/=?^_`{|}~-]+)*")
    private val localSuffixes = setOf("localhost", "local", "internal", "home", "lan", "corp", "onion", "arpa")

    private fun validDomain(host: String): Boolean {
        val labels = host.split('.')
        return host.length <= 253 && labels.size >= 2 && labels.all(domainLabel::matches) &&
            labels.last().any { it.isLetter() } && labels.last().lowercase() !in localSuffixes
    }

    /**
     * Accept only normal HTTPS website URLs, with no credentials, fragments, literal IPs,
     * private-name suffixes or unusual ports. A network caller must additionally check
     * resolved IP addresses and disable automatic redirects; this check does not resolve DNS.
     */
    fun isSafeHttpsUrl(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host ?: return false
        return uri.scheme.equals("https", ignoreCase = true) && uri.rawUserInfo == null &&
            uri.rawFragment == null && validDomain(host) &&
            (uri.rawAuthority.equals(host, ignoreCase = true) ||
                uri.rawAuthority.equals("$host:443", ignoreCase = true))
    }

    /** Don't recover partial URI strings from malformed or nested angle brackets. */
    private fun entries(header: String): List<String> {
        if ('<' !in header && '>' !in header) return listOf(header.trim())
        val entries = mutableListOf<String>()
        var start = 0
        var depth = 0
        var malformed = false
        header.forEachIndexed { index, char ->
            when (char) {
                '<' -> {
                    if (depth == 0) {
                        start = index + 1
                        malformed = false
                    } else malformed = true
                    depth++
                }
                '>' -> if (depth > 0) {
                    depth--
                    if (depth == 0 && !malformed) entries += header.substring(start, index).trim()
                }
            }
        }
        return entries
    }

    // Mailto is a URI, not an HTML form: an unescaped '+' is a literal plus.
    private fun decode(value: String): String? = runCatching {
        URLDecoder.decode(value.replace("+", "%2B"), "UTF-8")
    }.getOrNull()?.takeUnless { it.any { c -> c.isISOControl() || c == '\uFFFD' } }

    private fun parseMailto(raw: String): Pair<String, String?>? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        if (!uri.scheme.equals("mailto", true) || uri.rawFragment != null) return null
        val body = uri.rawSchemeSpecificPart ?: return null
        val address = decode(body.substringBefore('?')) ?: return null
        val local = address.substringBeforeLast('@', "")
        val domain = address.substringAfterLast('@', "")
        if (address.length > 254 || local.length > 64 || !localPart.matches(local) || !validDomain(domain)) return null
        val rawSubject = body.substringAfter('?', "").split('&')
            .firstOrNull { it.startsWith("subject=", true) }?.substringAfter('=')
        val subject = rawSubject?.let { decode(it) ?: return null }
        return address to subject
    }

    fun parse(header: String?, postHeader: String?): UnsubscribeOptions? {
        if (header.isNullOrBlank()) return null
        val entries = entries(header)
        val mailto = entries.firstNotNullOfOrNull(::parseMailto)
        val url = entries.firstOrNull(::isSafeHttpsUrl)
        if (mailto == null && url == null) return null
        val oneClick = url != null && postHeader?.trim().equals("List-Unsubscribe=One-Click", ignoreCase = true)
        return UnsubscribeOptions(mailto?.first, mailto?.second, url, oneClick)
    }
}
