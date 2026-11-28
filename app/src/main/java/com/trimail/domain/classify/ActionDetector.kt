package com.trimail.domain.classify

import com.trimail.domain.model.Category

/** Decides whether an incoming message is asking the user for something (the "Needs Reply" queue). */
object ActionDetector {

    private val requestPhrases = listOf(
        "can you", "could you", "would you", "will you", "can we", "could we", "are you able",
        "please let me know", "let me know", "please send", "please confirm", "please reply",
        "please advise", "please review", "get back to me", "your thoughts", "what do you think",
        "when are you", "when can you", "do you have", "are you free", "rsvp", "need you to",
        "waiting for your", "looking forward to hearing", "any update", "thoughts?",
    )

    private val quoteMarkers = listOf(
        Regex("^On .{5,200} wrote:\\s*$", RegexOption.MULTILINE),
        Regex("^-{2,}\\s*Original Message\\s*-{2,}", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE)),
        Regex("^From: .+$", RegexOption.MULTILINE),
        Regex("^_{5,}$", RegexOption.MULTILINE),
        Regex("^Sent from my ", RegexOption.MULTILINE),
    )

    /** Text the sender actually wrote in this message (quoted history and signatures removed). */
    fun latestContent(body: String): String {
        var text = body.replace("\r\n", "\n")
        for (marker in quoteMarkers) {
            marker.find(text)?.let { text = text.substring(0, it.range.first) }
        }
        text = text.lines().filterNot { it.trimStart().startsWith(">") }.joinToString("\n")
        text = text.substringBefore("\n-- \n")
        return text.trim()
    }

    fun needsReply(
        subject: String,
        body: String,
        fromEmail: String,
        category: Category,
        isBulk: Boolean,
    ): Boolean {
        if (category != Category.PRIMARY || isBulk) return false
        if (SmartCategorizer.isAutomatedSender(fromEmail)) return false
        val latest = latestContent(body).lowercase()
        if (latest.isBlank()) return subject.trim().endsWith("?")
        // Focus on the end of the message — that's where asks usually live.
        val tail = latest.takeLast(700)
        val sentences = tail.split(Regex("(?<=[.!?])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
        val lastFew = sentences.takeLast(3)
        if (lastFew.any { it.endsWith("?") }) return true
        if (requestPhrases.any { tail.contains(it) }) return true
        return subject.trim().endsWith("?")
    }
}
