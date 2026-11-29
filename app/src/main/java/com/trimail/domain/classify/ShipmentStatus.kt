package com.trimail.domain.classify

import com.trimail.domain.model.EmailMessage
import com.trimail.domain.model.PackageStatus
import com.trimail.domain.model.TrackedPackage

/** Reads a shipping email for where the package is: status, last known place, and expected delivery. */
object ShipmentStatus {

    data class Info(val status: PackageStatus, val location: String?, val eta: String?)

    private fun rx(vararg p: String) = Regex(p.joinToString("|"), RegexOption.IGNORE_CASE)

    private val DELIVERED = rx(
        "\\bwas delivered\\b", "\\b(?:has|have) been delivered\\b", "\\bis delivered\\b", "^delivered\\b", "\\bdelivered:",
        "\\b(?:package|order|parcel|shipment|item|it)\\s+(?:was\\s+|got\\s+)?delivered\\b", "\\bdelivered (?:on|at|to|today)\\b",
        "\\bleft at (?:the )?(?:front|back|side|mailbox|porch|door|garage|parcel locker)", "\\bdelivery (?:is )?complete",
        "\\bpicked up at\\b",
    )
    private val EXCEPTION = rx(
        "delivery exception", "delivery attempt(?:ed)?", "unable to deliver", "could not be delivered", "couldn't deliver",
        "was not delivered", "returned to (?:the )?sender", "return to sender", "is delayed", "has been delayed", "delivery delay",
        "held at", "awaiting (?:delivery )?(?:information|action)", "address (?:issue|problem|correction)", "available for pickup",
    )
    private val OUT_FOR_DELIVERY = rx("out for delivery", "arriving today", "arrives today", "will be delivered today", "delivery today")
    private val IN_TRANSIT = rx(
        "in transit", "on (?:its|the) way", "on the move", "\\bhas shipped\\b", "\\b(?:order|package|item)s? (?:has |have )?shipped\\b",
        "^shipped\\b", "\\bshipped:", "expected delivery", "estimated delivery", "\\barriving\\b", "\\barrives\\b", "departed",
        "arrived at", "en route", "picked up by", "accepted at", "processed (?:at|through)", "in-transit", "on schedule",
    )
    private val LABEL = rx(
        "label (?:has been )?created", "shipping label", "ready to ship", "preparing (?:your|to ship|for shipment)",
        "pre-shipment", "awaiting (?:carrier )?pickup", "shipment information (?:sent|received)", "order (?:is being )?processed",
    )

    // "DENVER, CO 80202", "Memphis, TN"
    private val CITY_STATE = Regex("\\b([A-Z][A-Za-z.' -]{1,28}?),\\s*([A-Z]{2})(?:\\s+(\\d{5})(?:-\\d{4})?)?\\b")
    private val PLACE = rx("(front door|front porch|back door|side door|porch|mailbox|parcel locker|garage|reception|leasing office|mail room|mailroom|post office)")

    private const val MONTH = "(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\.?"
    private const val DAY = "(?:mon|tue|tues|wed|thu|thur|thurs|fri|sat|sun)[a-z]*\\.?"
    private val ETA = Regex(
        "(?:expected delivery|estimated delivery|scheduled delivery|delivery date|arriving|arrives|get it|will arrive|delivered by)" +
            "(?:\\s+(?:on|by|date|is))?[\\s:]*((?:$DAY,?\\s+)?(?:$MONTH\\s+\\d{1,2}(?:st|nd|rd|th)?|\\d{1,2}/\\d{1,2})|today|tomorrow|$DAY)",
        RegexOption.IGNORE_CASE,
    )

    private val US_STATES = setOf(
        "AL","AK","AZ","AR","CA","CO","CT","DE","FL","GA","HI","ID","IL","IN","IA","KS","KY","LA","ME","MD","MA","MI","MN","MS",
        "MO","MT","NE","NV","NH","NJ","NM","NY","NC","ND","OH","OK","OR","PA","RI","SC","SD","TN","TX","UT","VT","VA","WA","WV",
        "WI","WY","DC","PR","AE","AP","AA",
    )

    fun read(subject: String, body: String): Info {
        val text = body.take(6000)
        // The subject is the carrier's headline, so it wins; then the body, most-final status first.
        val fromSubject = classify(subject)
        val (status, at) = fromSubject?.let { it to -1 } ?: classify(text, withPosition = true)?.let { it.first to it.second }
            ?: (PackageStatus.NONE to -1)
        val anchor = if (at >= 0) at else 0
        return Info(
            status,
            location(text, anchor, status),
            if (status == PackageStatus.DELIVERED) null else eta(subject) ?: eta(text),
        )
    }

    private fun classify(s: String): PackageStatus? = classify(s, false)?.first

    private fun classify(s: String, withPosition: Boolean): Pair<PackageStatus, Int>? {
        for ((st, r) in listOf(
            PackageStatus.DELIVERED to DELIVERED, PackageStatus.EXCEPTION to EXCEPTION,
            PackageStatus.OUT_FOR_DELIVERY to OUT_FOR_DELIVERY, PackageStatus.IN_TRANSIT to IN_TRANSIT,
            PackageStatus.LABEL_CREATED to LABEL,
        )) {
            val m = r.find(s) ?: continue
            return st to (if (withPosition) m.range.first else -1)
        }
        return null
    }

    /** A place near the status sentence (not the company address in the footer). */
    private fun location(text: String, anchor: Int, status: PackageStatus): String? {
        val window = text.substring(anchor.coerceIn(0, text.length), (anchor + 400).coerceAtMost(text.length))
        val city = CITY_STATE.findAll(window).firstOrNull { it.groupValues[2] in US_STATES }?.let {
            "${titleCase(cityName(it.groupValues[1]))}, ${it.groupValues[2]}"
        }
        val place = if (status == PackageStatus.DELIVERED) PLACE.find(window)?.value?.replaceFirstChar { it.uppercase() } else null
        return listOfNotNull(place, city).joinToString(" · ").ifBlank { null }
    }

    /** "Departed FedEx location MEMPHIS" -> "MEMPHIS"; "Salt Lake City" stays whole. */
    private fun cityName(raw: String): String {
        val words = raw.trim().split(Regex("\\s+"))
        val caps = words.takeLastWhile { w -> w.length > 1 && w == w.uppercase() && w.any { it.isLetter() } }
        if (caps.isNotEmpty()) return caps.takeLast(3).joinToString(" ")
        return words.takeLastWhile { it.firstOrNull()?.isUpperCase() == true }.takeLast(3).joinToString(" ").ifBlank { words.last() }
    }

    private fun titleCase(s: String) = if (s == s.uppercase()) s.lowercase().split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } } else s

    private fun eta(text: String): String? =
        ETA.find(text)?.groupValues?.get(1)?.trim()?.trimEnd(',', '.')?.replaceFirstChar { it.uppercase() }

    // ------------------------------------------------------------------ grouping

    private val CARRIER_SENDERS = Regex("(?i)(usps|ups\\.com|fedex|dhl|ontrac|informeddelivery|lasership|narvar|aftership|shipment-tracking|route\\.com)")
    private const val STALE_MS = 21L * 24 * 60 * 60 * 1000

    /** Turns tracking-bearing emails into one entry per package, newest news first. */
    fun group(messages: List<EmailMessage>, now: Long = System.currentTimeMillis()): List<TrackedPackage> {
        val byNumber = LinkedHashMap<String, MutableList<Pair<EmailMessage, com.trimail.domain.model.TrackingInfo>>>()
        for (m in messages) for (t in m.tracking) byNumber.getOrPut(t.number) { mutableListOf() } += m to t
        return byNumber.map { (number, items) ->
            val sorted = items.sortedByDescending { it.first.dateMillis }
            val newest = sorted.first()
            val withStatus = sorted.firstOrNull { it.second.status != null && it.second.status != PackageStatus.NONE }
            // Once any email says delivered, it stays delivered (later "rate your delivery" mail can't undo it).
            val delivered = sorted.firstOrNull { it.second.status == PackageStatus.DELIVERED }
            val status = when {
                delivered != null -> PackageStatus.DELIVERED
                withStatus != null -> withStatus.second.status!!
                else -> PackageStatus.NONE
            }
            val source = delivered ?: withStatus ?: newest
            val merchant = sorted.firstOrNull { !CARRIER_SENDERS.containsMatchIn(it.first.fromEmail + " " + it.first.fromName) }
                ?.first?.displayFrom ?: "${newest.second.carrier} package"
            TrackedPackage(
                number = number,
                carrier = newest.second.carrier,
                url = newest.second.url,
                status = status,
                location = source.second.location ?: sorted.firstNotNullOfOrNull { it.second.location },
                eta = if (status == PackageStatus.DELIVERED) null else sorted.firstNotNullOfOrNull { it.second.eta },
                merchant = merchant,
                latest = newest.first,
                emails = sorted.map { it.first }.distinctBy { it.key },
                settled = status == PackageStatus.DELIVERED || now - newest.first.dateMillis > STALE_MS,
            )
        }.sortedWith(compareBy<TrackedPackage> { it.settled }.thenByDescending { it.latest.dateMillis })
    }
}
