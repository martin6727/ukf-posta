package com.ukfmail.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.ukfmail.app.mail.BodyParser
import com.ukfmail.app.mail.MailBody
import com.ukfmail.app.mail.MailService
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * The text of mail, so search finds words inside messages and not only in sender and subject.
 * Kept lowercase without diacritics (see [SentStore.fold]) in the app's private files.
 */
class MailIndex(context: Context) {
    private val file = File(context.applicationContext.filesDir, "mail-index.json")

    @Synchronized
    fun all(): Map<String, String> {
        val o = runCatching { JSONObject(file.readText()) }.getOrNull() ?: return emptyMap()
        return o.keys().asSequence().associateWith { o.optString(it) }
    }

    @Synchronized
    fun put(entries: Map<String, String>) {
        if (entries.isEmpty()) return
        val map = LinkedHashMap(all())
        for ((k, v) in entries) map[k] = SentStore.fold(v).replace(Regex("\\s+"), " ").take(MAX_CHARS)
        // Newest entries last; drop the oldest when there are too many.
        val keep = map.entries.toList().takeLast(MAX_ENTRIES)
        val o = JSONObject()
        keep.forEach { (k, v) -> o.put(k, v) }
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    fun put(uid: String, body: MailBody) = put(mapOf(uid to textOf(body)))

    fun remove(uid: String) {
        val map = all() - uid
        file.delete()
        put(map)
    }

    @Synchronized
    fun clear() { file.delete() }

    companion object {
        private const val MAX_CHARS = 6000
        private const val MAX_ENTRIES = 600
        private const val WORK = "mail-index"

        fun textOf(b: MailBody): String = b.plainText.ifBlank { BodyParser.htmlToText(b.html) }.let(BodyParser::decodeEntities)

        /** Reads the text of recent inbox mail in the background (a few at a time, never marking it read). */
        fun enqueue(context: Context) {
            val req = OneTimeWorkRequestBuilder<MailIndexWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, req)
        }
    }
}

class MailIndexWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val store = Store(applicationContext)
        val c = store.credentials ?: return@withContext Result.success()
        val index = MailIndex(applicationContext)
        val mail = MailService(c.user, c.password, protocol = store.protocol)
        try {
            mail.connect()
            val have = index.all().keys
            val (headers, _) = mail.list("INBOX", count = 200)
            val todo = headers.filter { it.uid !in have }.take(60)
            val found = LinkedHashMap<String, String>()
            for (h in todo.reversed()) { // oldest first, so the newest end up kept
                val b = runCatching { mail.read("INBOX", h.uid, markSeen = false) }.getOrNull() ?: continue
                found[h.uid] = MailIndex.textOf(b)
                if (found.size >= 20) { index.put(found); found.clear() }
            }
            index.put(found)
            Result.success()
        } catch (e: Exception) {
            if (runAttemptCount < 2) Result.retry() else Result.success()
        } finally {
            mail.close()
        }
    }
}
