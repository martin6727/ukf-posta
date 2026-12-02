package com.ukfmail.app

import com.ukfmail.app.mail.MailBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How a reply is put together, shared by the app and the reply-from-notification. */
object Replies {
    fun to(b: MailBody): String =
        b.replyTo ?: Recipients.format(b.header.fromName.takeIf { it != b.header.fromEmail }, b.header.fromEmail)

    fun prefixed(prefix: String, subject: String) =
        if (subject.startsWith(prefix.trim(), ignoreCase = true)) subject else prefix + subject

    fun references(b: MailBody): String? = listOfNotNull(b.references, b.messageId).joinToString(" ").ifBlank { null }

    fun quote(b: MailBody): String {
        val fmt = SimpleDateFormat("d. M. yyyy 'o' H:mm", Locale.forLanguageTag("sk"))
        val who = b.header.fromName.ifBlank { b.header.fromEmail }
        val head = "Dňa ${fmt.format(Date(b.header.date))} $who napísal(a):\n"
        return head + b.plainText.lines().joinToString("\n") { "> $it" }
    }
}
