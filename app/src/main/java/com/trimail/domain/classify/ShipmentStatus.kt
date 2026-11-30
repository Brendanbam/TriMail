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

    // ------------------------------------------------------------------ carrier tracking pages

    private val LINE_STATUS = listOf(
        PackageStatus.DELIVERED to Regex("(?i)^(delivered\\b.*|your (?:item|package|shipment) (?:was|has been) delivered.*|delivery complete.*)$"),
        PackageStatus.EXCEPTION to Regex("(?i)^(alert\\b.*|delivery exception.*|delivery attempt.*|exception\\b.*|undeliverable.*|return(?:ed)? to sender.*|delayed.*|available for pickup.*|notice left.*)$"),
        PackageStatus.OUT_FOR_DELIVERY to Regex("(?i)^(out for delivery.*|on (?:the|its) way to you today.*)$"),
        PackageStatus.IN_TRANSIT to Regex("(?i)^(in transit.*|moving through network.*|on the way.*|on its way.*|arrived (?:at|in) .*|departed .*|accepted .*|picked up.*|shipped.*|in-transit.*|arriving .*|we have your package.*|on schedule.*)$"),
        PackageStatus.LABEL_CREATED to Regex("(?i)^(label created.*|shipping label created.*|pre-shipment.*|shipment information sent.*|label created, not yet in system.*|we're waiting.*)$"),
    )

    private val TIMESTAMP = Regex("(?i)(\\d{1,2}:\\d{2}|\\d{1,2}/\\d{1,2}|\\b(?:am|pm)\\b|\\b(?:jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?\\s+\\d{1,2}\\b)")
    private val ETA_HEAD = Regex("(?i)^(expected delivery|estimated delivery|scheduled delivery|delivery estimate)")

    /**
     * Reads the visible text of a carrier's tracking page.
     *
     * Order of trust: (1) the carrier's status sentence ("Your item arrived at… currently in transit",
     * "Your item was delivered…"); (2) a status line that has a scan time next to it; (3) an
     * "Expected delivery" date (so it's still on the way). Bare step labels — the greyed-out
     * "Delivered / Out for Delivery / On the Way" progress list — are never trusted on their own.
     */
    fun readLivePage(trackingNumber: String, pageText: String, now: Long = System.currentTimeMillis()): com.trimail.domain.model.LiveCheck? {
        if (pageText.isBlank()) return null
        // The WebView may still show the preceding parcel while a new carrier page loads.
        // Never promote a status until this page identifies the requested tracking number.
        if (trackingNumber.length < 10) return null
        val at = pageText.indexOf(trackingNumber, ignoreCase = true).takeIf { it >= 0 }
            ?: pageText.indexOf(trackingNumber.takeLast(10), ignoreCase = true).takeIf { it >= 0 }
            ?: return null
        val window = pageText.substring(at, (at + 5000).coerceAtMost(pageText.length))
        val lines = window.lines().map { it.trim() }.filter { it.isNotEmpty() && it.length < 300 }
        val eta = pageEta(lines)
        fun cityIn(t: String) = CITY_STATE.findAll(t).firstOrNull { it.groupValues[2] in US_STATES }
            ?.let { "${titleCase(cityName(it.groupValues[1]))}, ${it.groupValues[2]}" }

        // 1. Status sentences.
        val sentences = window.split(Regex("(?<=[.!])\\s+|\\n")).map { it.trim() }.filter { it.length in 25..300 }
        for (sn in sentences) {
            val st = classify(sn) ?: continue
            if (st == PackageStatus.NONE) continue
            return com.trimail.domain.model.LiveCheck(
                st, cityIn(sn), tidy(sn), now, if (st == PackageStatus.DELIVERED) null else eta,
            )
        }
        // 2. Status lines backed by a scan time on the same or next line.
        for ((i, line) in lines.withIndex()) {
            val st = LINE_STATUS.firstOrNull { it.second.matches(line) }?.first ?: continue
            val next = lines.getOrNull(i + 1).orEmpty()
            val hasDetail = line.contains(',') || line.length > 24
            if (!TIMESTAMP.containsMatchIn(line) && !TIMESTAMP.containsMatchIn(next) && !hasDetail) continue
            val near = lines.subList(i, (i + 6).coerceAtMost(lines.size)).joinToString("\n")
            return com.trimail.domain.model.LiveCheck(st, cityIn(near), tidy(line), now, if (st == PackageStatus.DELIVERED) null else eta)
        }
        // 3. Only a delivery estimate: still on the way.
        if (eta != null) return com.trimail.domain.model.LiveCheck(PackageStatus.IN_TRANSIT, cityIn(window), null, now, eta)
        return null
    }

    /** "Expected Delivery by / FRIDAY / 4 / December / 2026" -> "Friday, December 4". */
    private fun pageEta(lines: List<String>): String? {
        val i = lines.indexOfFirst { ETA_HEAD.containsMatchIn(it) }.takeIf { it >= 0 } ?: return null
        val chunk = lines.subList(i, (i + 6).coerceAtMost(lines.size)).joinToString(" ")
        val day = Regex("(?i)\\b(mon|tue|wed|thu|fri|sat|sun)[a-z]*\\b").find(chunk)?.value
        val month = Regex("(?i)\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\b").find(chunk)
        val num = Regex("\\b([1-9]|[12]\\d|3[01])\\b").findAll(chunk).firstOrNull { m ->
            // the day of month, not a year or a time
            !chunk.substring(m.range.last + 1).trimStart().startsWith(":")
        }?.value
        val md = Regex("\\b(\\d{1,2}/\\d{1,2})\\b").find(chunk)?.value
        val cap = { s: String -> s.lowercase().replaceFirstChar { it.uppercase() } }
        return when {
            month != null && num != null -> listOfNotNull(day?.let(cap), "${cap(month.value)} $num").joinToString(", ")
            md != null -> listOfNotNull(day?.let(cap), md).joinToString(" ")
            day != null -> cap(day)
            else -> null
        }
    }

    private fun tidy(s: String): String {
        val t = if (s == s.uppercase()) s.lowercase().replaceFirstChar { it.uppercase() } else s
        return if (t.length <= 120) t else t.take(117).substringBeforeLast(' ') + "…"
    }

    // ------------------------------------------------------------------ delivery-date reasoning

    private val MONTHS = listOf("jan","feb","mar","apr","may","jun","jul","aug","sep","oct","nov","dec")

    /** Turns "Saturday, October 31" / "Nov 3" / "11/3" / "tomorrow" (said in an email sent at [sentAt]) into a date. */
    fun etaDate(eta: String, sentAt: Long): java.time.LocalDate? {
        val zone = java.time.ZoneId.systemDefault()
        val sent = java.time.Instant.ofEpochMilli(sentAt).atZone(zone).toLocalDate()
        val e = eta.lowercase()
        if (e.startsWith("today")) return sent
        if (e.startsWith("tomorrow")) return sent.plusDays(1)
        Regex("([a-z]{3})[a-z]*\\.?\\s+(\\d{1,2})").findAll(e).forEach { m ->
            val mi = MONTHS.indexOf(m.groupValues[1])
            if (mi >= 0) return dateNear(sent, mi + 1, m.groupValues[2].toInt())
        }
        Regex("(\\d{1,2})/(\\d{1,2})").find(e)?.let { return dateNear(sent, it.groupValues[1].toInt(), it.groupValues[2].toInt()) }
        val days = listOf("mon","tue","wed","thu","fri","sat","sun")
        days.indexOfFirst { e.startsWith(it) }.takeIf { it >= 0 }?.let { d ->
            var date = sent
            repeat(7) { if (date.dayOfWeek.value - 1 == d) return date; date = date.plusDays(1) }
        }
        return null
    }

    private fun dateNear(sent: java.time.LocalDate, month: Int, day: Int): java.time.LocalDate? = runCatching {
        var d = java.time.LocalDate.of(sent.year, month, day)
        if (d.isBefore(sent.minusMonths(6))) d = d.plusYears(1)
        d
    }.getOrNull()

    // ------------------------------------------------------------------ grouping

    private val CARRIER_SENDERS = Regex("(?i)(usps|ups\\.com|fedex|dhl|ontrac|informeddelivery|lasership|narvar|aftership|shipment-tracking|route\\.com)")
    private const val STALE_MS = 21L * 24 * 60 * 60 * 1000

    /** Turns tracking-bearing emails into one entry per package, newest news first. */
    fun group(
        messages: List<EmailMessage>,
        now: Long = System.currentTimeMillis(),
        live: Map<String, com.trimail.domain.model.LiveCheck> = emptyMap(),
    ): List<TrackedPackage> {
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
            val etaItem = sorted.firstOrNull { it.second.eta != null }
            val check = live[number]?.takeIf { it.status != PackageStatus.NONE }
            // Emails often stop at "Expected delivery…". If that day is well past (or there's been no news
            // for weeks), it was almost certainly delivered — say so, as a guess, until the carrier confirms.
            val etaPassed = etaItem?.let { etaDate(it.second.eta!!, it.first.dateMillis) }
                ?.let { java.time.LocalDate.now().isAfter(it.plusDays(2)) } == true
            val stale = now - newest.first.dateMillis > STALE_MS
            val guess = check == null && status != PackageStatus.DELIVERED && status != PackageStatus.EXCEPTION && (etaPassed || stale)
            val finalStatus = check?.status ?: if (guess) PackageStatus.DELIVERED else status
            TrackedPackage(
                number = number,
                carrier = newest.second.carrier,
                url = newest.second.url,
                status = finalStatus,
                location = check?.location ?: source.second.location ?: sorted.firstNotNullOfOrNull { it.second.location },
                eta = if (finalStatus == PackageStatus.DELIVERED) null else check?.eta ?: etaItem?.second?.eta,
                merchant = merchant,
                latest = newest.first,
                emails = sorted.map { it.first }.distinctBy { it.key },
                settled = finalStatus == PackageStatus.DELIVERED || stale,
                assumed = guess,
                detail = check?.detail,
                checkedAt = live[number]?.checkedAt,
            )
        }.sortedWith(compareBy<TrackedPackage> { it.settled }.thenByDescending { it.latest.dateMillis })
    }
}
