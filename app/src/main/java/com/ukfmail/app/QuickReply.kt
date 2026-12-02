package com.ukfmail.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.ukfmail.app.mail.BadLoginException
import com.ukfmail.app.mail.MailService
import com.ukfmail.app.mail.OutgoingMail
import com.ukfmail.app.mail.Protocol
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A reply typed straight into a new-mail notification. */
object QuickReply {
    fun enqueue(context: Context, uid: String, text: String) {
        val req = OneTimeWorkRequestBuilder<QuickReplyWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(workDataOf("uid" to uid, "text" to text))
            .build()
        WorkManager.getInstance(context).enqueue(req)
    }
}

class QuickReplyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val ctx = applicationContext
        val uid = inputData.getString("uid") ?: return@withContext Result.success()
        val text = inputData.getString("text")?.trim().orEmpty()
        if (text.isEmpty()) return@withContext Result.success()
        val store = Store(ctx)
        val creds = store.credentials ?: return@withContext Result.success()
        val mail = MailService(creds.user, creds.password, protocol = store.protocol)
        try {
            store.protocol = mail.connect()
            val original = mail.read("INBOX", uid, markSeen = true)
            val from = store.emailAddress?.trim()?.ifBlank { null } ?: "${creds.user}@student.ukf.sk"
            val to = Replies.to(original)
            val subject = Replies.prefixed("Re: ", original.header.subject)
            val body = text + "\n\n" + Replies.quote(original)
            mail.send(
                OutgoingMail(
                    from = from, fromName = store.displayName, to = to, cc = "", subject = subject, body = body,
                    inReplyTo = original.messageId, references = Replies.references(original), attachments = emptyList(),
                )
            )
            val now = System.currentTimeMillis()
            val sent = SentStore(ctx)
            if (store.protocol == Protocol.POP3) {
                sent.add(SentMail("s$now", now, from, store.displayName, to, "", subject, body, emptyList()))
                store.popSeen = store.popSeen + uid
            } else {
                sent.remember(to, now)
            }
            store.knownUnread = store.knownUnread - uid
            StudyWidget.update(ctx)
            Notifier.showReplyResult(ctx, uid, ok = true, text = "Odoslané pre ${Recipients.split(to).firstOrNull()?.let { Recipients.display(it) } ?: to}")
            Result.success()
        } catch (e: BadLoginException) {
            Notifier.showReplyResult(ctx, uid, ok = false, text = "Prihlásenie zlyhalo. Odpovedz v appke.")
            Result.success()
        } catch (e: IOException) {
            if (runAttemptCount < 2) return@withContext Result.retry()
            Notifier.showReplyResult(ctx, uid, ok = false, text = "Odpoveď sa neodoslala (${e.message}). Skús to v appke.")
            Result.success()
        } finally {
            mail.close()
        }
    }
}
