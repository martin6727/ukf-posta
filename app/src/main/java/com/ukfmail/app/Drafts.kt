package com.ukfmail.app

import android.content.Context
import android.net.Uri
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/** A draft as it is kept on the phone. Attachments are copied into the app, so they survive restarts. */
data class SavedDraft(
    val id: String,
    val updated: Long,
    val from: String,
    val to: String,
    val cc: String,
    val subject: String,
    val body: String,
    val inReplyTo: String?,
    val references: String?,
    val attachments: List<DraftAttachment>,
) {
    fun toDraft() = Draft(
        to = to, cc = cc, subject = subject, body = body,
        inReplyTo = inReplyTo, references = references, attachments = attachments, draftId = id,
    )
}

/** Drafts in the app's private files: drafts/drafts.json plus a folder of attachments per draft. */
class DraftStore(context: Context) {
    private val app = context.applicationContext
    private val dir = File(app.filesDir, "drafts")
    private val file = File(dir, "drafts.json")

    @Synchronized
    fun all(): List<SavedDraft> {
        val a = runCatching { JSONArray(file.readText()) }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { runCatching { a.getJSONObject(it).toDraft() }.getOrNull() }
            .sortedByDescending { it.updated }
    }

    fun get(id: String): SavedDraft? = all().firstOrNull { it.id == id }

    /** Saves [d] (new or over its earlier version) and returns its id. */
    @Synchronized
    fun save(d: Draft, from: String): String {
        val id = d.draftId ?: "d${System.currentTimeMillis()}"
        val attDir = File(dir, id).apply { mkdirs() }
        // Copy picked files in once; ones already here stay.
        val atts = d.attachments.mapNotNull { a ->
            if (a.uri.scheme == "file" && a.uri.path?.startsWith(attDir.path) == true) return@mapNotNull a
            runCatching {
                val target = uniqueFile(attDir, a.name)
                app.contentResolver.openInputStream(a.uri)!!.use { input -> target.outputStream().use { input.copyTo(it) } }
                a.copy(uri = Uri.fromFile(target), size = target.length())
            }.getOrNull()
        }
        // Files of attachments that were removed from the draft go.
        val kept = atts.mapNotNull { it.uri.path }.toSet()
        attDir.listFiles()?.filter { it.path !in kept }?.forEach { it.delete() }

        val saved = SavedDraft(id, System.currentTimeMillis(), from, d.to, d.cc, d.subject, d.body, d.inReplyTo, d.references, atts)
        write(listOf(saved) + all().filter { it.id != id })
        return id
    }

    @Synchronized
    fun remove(id: String) {
        File(dir, id).deleteRecursively()
        write(all().filter { it.id != id })
    }

    @Synchronized
    fun clear() { dir.deleteRecursively() }

    private fun uniqueFile(dir: File, name: String): File {
        val safe = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").ifBlank { "priloha" }
        var f = File(dir, safe)
        var i = 1
        while (f.exists()) f = File(dir, "${safe.substringBeforeLast('.')}($i)" + safe.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }).also { i++ }
        return f
    }

    private fun write(list: List<SavedDraft>) {
        dir.mkdirs()
        val a = JSONArray()
        list.forEach { a.put(it.toJson()) }
        val tmp = File(dir, "drafts.json.tmp")
        tmp.writeText(a.toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    private fun SavedDraft.toJson() = JSONObject()
        .put("id", id).put("updated", updated).put("from", from).put("to", to).put("cc", cc)
        .put("subject", subject).put("body", body).put("inReplyTo", inReplyTo ?: "").put("references", references ?: "")
        .put("att", JSONArray().apply {
            attachments.forEach { put(JSONObject().put("uri", it.uri.toString()).put("name", it.name).put("size", it.size).put("mime", it.mimeType)) }
        })

    private fun JSONObject.toDraft(): SavedDraft {
        val att = optJSONArray("att") ?: JSONArray()
        return SavedDraft(
            id = getString("id"), updated = optLong("updated"), from = optString("from"),
            to = optString("to"), cc = optString("cc"), subject = optString("subject"), body = optString("body"),
            inReplyTo = optString("inReplyTo").ifBlank { null }, references = optString("references").ifBlank { null },
            attachments = (0 until att.length()).map { i ->
                att.getJSONObject(i).let { o ->
                    DraftAttachment(Uri.parse(o.getString("uri")), o.optString("name"), o.optLong("size"), o.optString("mime", "application/octet-stream"))
                }
            }.filter { a -> a.uri.path?.let { File(it).exists() } == true },
        )
    }
}
