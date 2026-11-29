package com.trimail.data.remote

import java.nio.charset.Charset

/** Picks the charset named in a Content-Type header ("text/html; charset=windows-1252"), defaulting to UTF-8. */
object Charsets2 {
    private val CHARSET = Regex("(?i)charset\\s*=\\s*\"?([^\";\\s]+)")

    fun of(contentType: String?): Charset {
        val name = contentType?.let { CHARSET.find(it)?.groupValues?.get(1) } ?: return Charsets.UTF_8
        val java = runCatching { javax.mail.internet.MimeUtility.javaCharset(name) }.getOrDefault(name)
        return runCatching { Charset.forName(java) }.getOrDefault(Charsets.UTF_8)
    }
}
