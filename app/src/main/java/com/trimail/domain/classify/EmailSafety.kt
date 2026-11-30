package com.trimail.domain.classify

import com.trimail.domain.model.ImageMode

/** What remote content a single rendered message may load. */
enum class ImagePolicy { ALLOW_ALL, BLOCK_TRACKERS, BLOCK_ALL }

/**
 * Decides when an email is "unsafe" enough to block its remote content, and finds tracking pixels.
 * Pure Kotlin, on-device, no network.
 */
object EmailSafety {

    /** Suspicion takes precedence over the global setting, but the user can opt in for this message. */
    fun imagePolicy(mode: ImageMode, suspicious: Boolean, manuallyAllowed: Boolean): ImagePolicy = when {
        manuallyAllowed -> ImagePolicy.ALLOW_ALL
        suspicious || mode == ImageMode.BLOCK -> ImagePolicy.BLOCK_ALL
        mode == ImageMode.ALWAYS -> ImagePolicy.ALLOW_ALL
        else -> ImagePolicy.BLOCK_TRACKERS
    }

    // ---------------------------------------------------------------- tracking pixels

    /**
     * Known open-tracking hosts. Entries ending in "." match a host prefix ("pixel.x.com"),
     * entries with "/" match host+path, anything else matches the host or a parent domain.
     */
    private val trackerHosts = listOf(
        "mailtrack.io", "t.yesware.com", "app.mixmax.com/api/track", "t.sidekickopen", "pixel.", "trk.", "beacon.",
        "ct.sendgrid.net/wf/open", "pstmrk.it", "list-manage.com/track", "mandrillapp.com/track", "exct.net",
        "rs6.net/on.jsp", "mailstat.us", "getnotify.com", "bananatag.com", "mailfoogae.appspot.com",
        "track.hubspot.com", "t.hubspotemail.net", "sendibt", "klaviyomail.com/open", "email-opens", "emltrk.com",
    )

    /** Path patterns used by open-tracking pixels. */
    private val trackerPath = Regex(
        "(/open(\\.gif|\\.png|\\.php|\\.aspx)?([/?]|$)|/wf/open|/track/open|/o\\.gif|/e/o/|/pixel(\\.gif|\\.png)?([/?]|$)|/beacon|/openrate|/imp\\?|/trk\\?)",
        RegexOption.IGNORE_CASE,
    )

    fun isTrackerUrl(url: String): Boolean {
        val u = url.lowercase().let { if (it.startsWith("//")) "https:$it" else it }
        if (!u.startsWith("http")) return false
        val hostAndPath = u.substringAfter("://")
        val host = hostAndPath.substringBefore('/').substringBefore('?')
        val hostHit = trackerHosts.any { t ->
            when {
                t.contains('/') -> hostAndPath.contains(t)
                t.endsWith('.') -> host.startsWith(t)
                else -> host == t || host.endsWith(".$t") || host.contains(t)
            }
        }
        return hostHit || trackerPath.containsMatchIn(hostAndPath.substring(host.length))
    }

    private val imgTag = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)
    private val srcAttr = Regex("\\bsrc\\s*=\\s*[\"']?([^\"'\\s>]+)", RegexOption.IGNORE_CASE)
    private val tinyDim = Regex(
        "\\b(width|height)\\s*=\\s*[\"']?\\s*[0-3](px)?\\s*[\"']?(\\s|/|>)|\\b(width|height)\\s*:\\s*[0-3]px|display\\s*:\\s*none|visibility\\s*:\\s*hidden",
        RegexOption.IGNORE_CASE,
    )

    /** Removes invisible/tiny remote images and known tracker images. Returns the cleaned HTML and how many were removed. */
    fun stripTrackers(html: String): Pair<String, Int> {
        var removed = 0
        val out = imgTag.replace(html) { m ->
            val tag = m.value
            val src = srcAttr.find(tag)?.groupValues?.get(1).orEmpty()
            val remote = src.startsWith("http", ignoreCase = true) || src.startsWith("//")
            if (remote && (tinyDim.containsMatchIn(tag) || isTrackerUrl(src))) {
                removed++
                ""
            } else tag
        }
        return out to removed
    }

    // ---------------------------------------------------------------- suspicious emails

    /** Brand words often used in phishing display names, mapped to the domains they really send from. */
    private val brands = mapOf(
        "paypal" to listOf("paypal.com"),
        "amazon" to listOf("amazon.com", "amazon.co.uk", "amazonses.com", "amazon.ca"),
        "apple" to listOf("apple.com", "icloud.com"),
        "icloud" to listOf("apple.com", "icloud.com"),
        "microsoft" to listOf("microsoft.com", "outlook.com", "live.com", "office.com"),
        "outlook" to listOf("microsoft.com", "outlook.com"),
        "google" to listOf("google.com", "gmail.com", "youtube.com"),
        "netflix" to listOf("netflix.com"),
        "usps" to listOf("usps.com", "usps.gov"),
        "fedex" to listOf("fedex.com"),
        "ups" to listOf("ups.com"),
        "dhl" to listOf("dhl.com"),
        "chase" to listOf("chase.com", "jpmorgan.com"),
        "wells fargo" to listOf("wellsfargo.com"),
        "bank of america" to listOf("bankofamerica.com", "bofa.com"),
        "capital one" to listOf("capitalone.com"),
        "usaa" to listOf("usaa.com"),
        "navy federal" to listOf("navyfederal.org"),
        "coinbase" to listOf("coinbase.com"),
        "venmo" to listOf("venmo.com"),
        "cash app" to listOf("cash.app", "square.com", "squareup.com"),
        "irs" to listOf("irs.gov"),
        "geek squad" to listOf("bestbuy.com"),
        "norton" to listOf("norton.com", "nortonlifelock.com", "gen.com"),
        "mcafee" to listOf("mcafee.com"),
        "steam" to listOf("steampowered.com", "steamcommunity.com"),
        "facebook" to listOf("facebook.com", "facebookmail.com", "meta.com"),
        "instagram" to listOf("instagram.com", "facebookmail.com", "meta.com"),
        "walmart" to listOf("walmart.com"),
        "costco" to listOf("costco.com"),
        "yahoo" to listOf("yahoo.com", "yahoo.net", "yahooinc.com"),
    )

    private val freeMail = setOf("gmail.com", "yahoo.com", "outlook.com", "hotmail.com", "aol.com", "icloud.com", "proton.me", "protonmail.com", "gmx.com", "mail.com")

    private val urgentPhrases = listOf(
        "verify your account", "account has been suspended", "account will be suspended", "unusual sign-in activity",
        "confirm your identity", "update your payment", "your account is locked", "suspicious activity",
        "final notice", "gift card", "wire transfer", "click here immediately", "within 24 hours", "password expires",
    )

    private val anchor = Regex("<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>([\\s\\S]*?)</a>", RegexOption.IGNORE_CASE)
    private val domainLike = Regex("^(https?://)?(www\\.)?([a-z0-9-]+\\.)+[a-z]{2,}(/\\S*)?$", RegexOption.IGNORE_CASE)
    private val ipHost = Regex("^https?://\\d{1,3}(\\.\\d{1,3}){3}", RegexOption.IGNORE_CASE)

    private fun host(url: String) = url.substringAfter("://", url).substringBefore('/').substringBefore('?').substringBefore(':').lowercase().removePrefix("www.")

    /** Last two labels ("mail.amazon.com" -> "amazon.com"); good enough for mismatch checks. */
    private fun base(h: String): String = h.split('.').takeLast(2).joinToString(".")

    private fun domainMatches(emailDomain: String, allowed: List<String>) =
        allowed.any { emailDomain == it || emailDomain.endsWith(".$it") }

    /**
     * Returns a short human reason when the email looks like phishing / a scam, or null when it looks fine.
     * Bulk mail with a proper List-Unsubscribe header gets a pass on link-tracker mismatches (normal for newsletters).
     */
    fun suspiciousReason(
        fromName: String,
        fromEmail: String,
        subject: String,
        bodyText: String,
        bodyHtml: String?,
        isBulk: Boolean,
    ): String? {
        val domain = fromEmail.substringAfter('@', "").lowercase()
        val name = fromName.lowercase()

        // 1) Display name claims a brand the sending domain doesn't belong to.
        for ((brand, domains) in brands) {
            val pattern = Regex("\\b" + Regex.escape(brand) + "\\b")
            if (pattern.containsMatchIn(name) && domain.isNotEmpty() && !domainMatches(domain, domains)) {
                val viaFreeMail = domain in freeMail
                return "The sender calls itself “${fromName.trim()}” but the email came from ${if (viaFreeMail) "a personal $domain address" else domain}"
            }
        }

        val html = bodyHtml.orEmpty()
        // 2) Links pointing at raw IP addresses.
        if (anchor.findAll(html).any { ipHost.containsMatchIn(it.groupValues[1]) }) {
            return "It contains links to a raw IP address instead of a website"
        }

        // 3) Link text shows one website but the link goes somewhere else (skip normal newsletter click-trackers).
        if (!isBulk) {
            for (m in anchor.findAll(html)) {
                val href = m.groupValues[1].trim()
                if (!href.startsWith("http", true)) continue
                val text = m.groupValues[2].replace(Regex("<[^>]+>"), "").replace("&nbsp;", " ").trim()
                if (!domainLike.matches(text)) continue
                val shown = base(host(if (text.contains("://")) text else "http://$text"))
                val real = base(host(href))
                if (shown.isNotEmpty() && real.isNotEmpty() && shown != real) {
                    return "A link says $shown but actually goes to $real"
                }
            }
        }

        // 4) Pressure language from a personal/free-mail address claiming account problems.
        val lower = (subject + "\n" + bodyText.take(3000)).lowercase()
        val urgent = urgentPhrases.count { lower.contains(it) }
        if (urgent >= 2 && domain in freeMail) {
            return "It pressures you about your account and comes from a personal $domain address"
        }
        return null
    }
}
