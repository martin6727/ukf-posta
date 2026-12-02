package com.ukfmail.app

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.ukfmail.app.mail.Attachment
import com.ukfmail.app.mail.BadLoginException
import com.ukfmail.app.mail.FolderRole
import com.ukfmail.app.mail.MailBody
import com.ukfmail.app.mail.MailFolder
import com.ukfmail.app.mail.MailHeader
import com.ukfmail.app.mail.MailService
import com.ukfmail.app.mail.OutgoingAttachment
import com.ukfmail.app.mail.OutgoingMail
import com.ukfmail.app.mail.Protocol
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface Screen {
    data object Inbox : Screen
    data class Read(val header: MailHeader) : Screen
    data class Write(val draft: Draft) : Screen
}

data class DraftAttachment(val uri: Uri, val name: String, val size: Long, val mimeType: String)

data class Draft(
    val to: String = "",
    val cc: String = "",
    val subject: String = "",
    val body: String = "",
    val inReplyTo: String? = null,
    val references: String? = null,
    val attachments: List<DraftAttachment> = emptyList(),
    /** Set once the draft is saved on the phone (Koncepty). */
    val draftId: String? = null,
)

/** A mail waiting a few seconds before it really goes, so it can be taken back. */
data class PendingSend(val draft: Draft, val from: String)

enum class MailFilter(val label: String) { ALL("Všetky"), UNREAD("Neprečítané"), FLAGGED("S hviezdičkou"), ATTACHMENTS("S prílohou") }

private val INBOX = MailFolder("INBOX", "Doručená pošta", FolderRole.INBOX, -1)

/** Sent mail kept on the phone, for accounts whose server has no Sent folder (POP3). */
val LOCAL_SENT = MailFolder("local:sent", "Odoslané", FolderRole.SENT, -1)

/** Drafts kept on the phone; always there, since the app saves drafts locally. */
val LOCAL_DRAFTS = MailFolder("local:drafts", "Koncepty", FolderRole.DRAFTS, -1)

fun isLocal(folder: String) = folder.startsWith("local:")

/** Adds the phone's own Sent folder when the server has none, and the phone's drafts. */
private fun withLocalSent(list: List<MailFolder>): List<MailFolder> {
    val withSent = if (list.any { it.role == FolderRole.SENT }) list else list + LOCAL_SENT
    val drafts = if (list.any { it.role == FolderRole.DRAFTS }) LOCAL_DRAFTS.copy(name = "Koncepty v telefóne") else LOCAL_DRAFTS
    return withSent + drafts
}

class MailViewModel(app: Application) : AndroidViewModel(app) {
    private val store = Store(app)
    private val sent = SentStore(app)
    private val drafts = DraftStore(app)
    private val index = MailIndex(app)

    /** Mail text for search, by uid (lowercase, no diacritics). */
    private var indexText by mutableStateOf<Map<String, String>>(emptyMap())
    private val lock = Mutex()
    private var service: MailService? = null

    val stack = mutableStateListOf<Screen>(Screen.Inbox)
    val screen: Screen get() = stack.last()

    var folders by mutableStateOf(withLocalSent(listOf(INBOX))); private set

    /** People the user has written to, for suggestions while typing To/Cc. */
    var contacts by mutableStateOf(sent.contacts()); private set

    /** Addresses offered in the From field: the main one first, then those added in settings. */
    val senderOptions: List<String>
        get() {
            val main = store.emailAddress?.trim()?.ifBlank { null }
                ?: store.userName?.let { "$it@student.ukf.sk" }
            return (listOfNotNull(main) + store.extraSenders).distinctBy { it.lowercase() }
        }
    var folder by mutableStateOf(INBOX); private set
    var messages by mutableStateOf<List<MailHeader>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var refreshing by mutableStateOf(false); private set
    var loadingMore by mutableStateOf(false); private set
    var canLoadMore by mutableStateOf(false); private set
    var listError by mutableStateOf<String?>(null); private set
    var query by mutableStateOf("")
    var filter by mutableStateOf(MailFilter.ALL)

    var body by mutableStateOf<MailBody?>(null); private set
    var bodyError by mutableStateOf<String?>(null); private set
    var showRemote by mutableStateOf(false)
    var sending by mutableStateOf(false); private set
    /** The mail counting down before it goes ("Vrátiť späť" is offered meanwhile). */
    var pendingSend by mutableStateOf<PendingSend?>(null); private set
    private var sendJob: Job? = null

    /** One-shot message for the snackbar. */
    var toast by mutableStateOf<String?>(null)
    /** Set when the stored password stopped working. */
    var loginRejected by mutableStateOf(false); private set

    private var oldestIndex = 0
    private var openJob: Job? = null

    val protocol: Protocol? get() = store.protocol
    val ownAddress: String get() = store.emailAddress.orEmpty()

    /** First name for the greeting: from the name in settings, else from meno.priezvisko@student.ukf.sk. */
    val firstName: String
        get() = store.displayName?.trim()?.substringBefore(' ')?.takeIf { it.isNotBlank() }
            ?: ownAddress.substringBefore('@').substringBefore('.').takeIf { it.isNotBlank() && it.first().isLetter() }
                ?.replaceFirstChar { it.uppercase() }
            ?: ""

    init {
        refresh(initial = true)
        viewModelScope.launch { indexText = withContext(Dispatchers.IO) { index.all() } }
        MailIndex.enqueue(app)
    }

    // --- connection ---

    private suspend fun <T> mail(block: (MailService) -> T): T = withContext(Dispatchers.IO) {
        lock.withLock {
            val s = service ?: run {
                val c = store.credentials ?: throw BadLoginException()
                MailService(c.user, c.password, protocol = store.protocol).also { service = it }
            }
            try {
                store.protocol = s.connect()
                block(s)
            } catch (e: IOException) {
                // Drop the connection so the next call starts fresh.
                s.close(); service = null
                throw e
            }
        }
    }

    private fun fail(e: Throwable): String {
        if (e is BadLoginException) loginRejected = true
        return when (e) {
            is BadLoginException -> "Heslo už nefunguje. Prihlás sa znova."
            else -> e.message ?: "Niečo sa pokazilo"
        }
    }

    // --- list ---

    fun refresh(initial: Boolean = false) {
        if (refreshing || loading) return
        if (isLocal(folder.fullName)) {
            listError = null
            canLoadMore = false
            if (messages.isEmpty()) loading = true else refreshing = true
            val target = folder.fullName
            viewModelScope.launch {
                try {
                    val list = withContext(Dispatchers.IO) {
                        if (target == LOCAL_DRAFTS.fullName) drafts.all().map { it.toHeader() } else sent.all().map { it.toHeader() }
                    }
                    if (!initial && messages.isNotEmpty()) kotlinx.coroutines.delay(350) // let the pull indicator show
                    if (folder.fullName == target) messages = list
                    contacts = sent.contacts()
                } finally {
                    loading = false; refreshing = false
                }
            }
            return
        }
        if (initial || messages.isEmpty()) loading = true else refreshing = true
        listError = null
        viewModelScope.launch {
            try {
                val target = folder
                val (list, start) = mail { it.list(target.fullName) }
                messages = applyLocalSeen(list)
                oldestIndex = start
                canLoadMore = start > 1
                if (initial) loadFolders()
                if (target.role == FolderRole.INBOX) {
                    Notifier.cancelSummary(getApplication())
                    rememberSenders(list)
                }
            } catch (e: Exception) {
                listError = fail(e)
            } finally {
                loading = false; refreshing = false
            }
        }
    }

    fun loadMore() {
        if (loadingMore || !canLoadMore) return
        loadingMore = true
        viewModelScope.launch {
            try {
                val target = folder
                val (list, start) = mail { it.list(target.fullName, olderThan = oldestIndex) }
                messages = messages + applyLocalSeen(list).filter { n -> messages.none { it.uid == n.uid } }
                oldestIndex = start
                canLoadMore = start > 1
                if (target.role == FolderRole.INBOX) rememberSenders(list)
            } catch (e: Exception) {
                toast = fail(e)
            } finally {
                loadingMore = false
            }
        }
    }

    /** People who wrote in become suggestions too (after those the user wrote to). */
    private suspend fun rememberSenders(list: List<MailHeader>) {
        withContext(Dispatchers.IO) {
            sent.rememberSenders(list.map { Triple(it.fromName, it.fromEmail, it.date) }, senderOptions)
        }
        contacts = sent.contacts()
    }

    private suspend fun loadFolders() {
        runCatching { mail { it.folders() } }.onSuccess { list ->
            if (list.isNotEmpty()) folders = withLocalSent(list)
            folders.firstOrNull { it.fullName == folder.fullName }?.let { folder = it }
        }
        if (store.emailAddress.isNullOrBlank()) {
            runCatching { mail { it.guessOwnAddress() } }.getOrNull()?.let { store.emailAddress = it }
        }
    }

    fun selectFolder(f: MailFolder) {
        if (f.fullName == folder.fullName) return
        folder = f
        messages = emptyList()
        canLoadMore = false
        query = ""
        refresh()
    }

    val visibleMessages: List<MailHeader>
        get() {
            val q = query.trim()
            // Sent mail shows no filters, so one picked in another folder must not hide it.
            val base = when (if (folder.role == FolderRole.SENT || isLocal(folder.fullName)) MailFilter.ALL else filter) {
                MailFilter.ALL -> messages
                MailFilter.UNREAD -> messages.filter { !it.seen }
                MailFilter.FLAGGED -> messages.filter { it.flagged }
                MailFilter.ATTACHMENTS -> messages.filter { it.hasAttachments }
            }
            if (q.isEmpty()) return base
            // Sender, subject and the mail's text, all without diacritics ("skuska" finds "Skúška").
            val fq = SentStore.fold(q)
            val text = indexText
            return base.filter {
                SentStore.fold(it.subject).contains(fq) || SentStore.fold(it.fromName).contains(fq) ||
                    it.fromEmail.contains(q, true) || text[it.uid]?.contains(fq) == true
            }
        }

    /** True when the text of some loaded mail has not been read for search yet. */
    val searchIncomplete: Boolean
        get() = query.isNotBlank() && !isLocal(folder.fullName) && messages.any { it.uid !in indexText }

    private fun applyLocalSeen(list: List<MailHeader>): List<MailHeader> {
        if (store.protocol != Protocol.POP3) return list
        val seen = store.popSeen
        return list.map { if (it.uid in seen) it.copy(seen = true) else it }
    }

    private fun updateHeader(uid: String, change: (MailHeader) -> MailHeader) {
        messages = messages.map { if (it.uid == uid) change(it) else it }
        body?.let { b -> if (b.header.uid == uid) body = b.copy(header = change(b.header)) }
    }

    // --- reading ---

    /** Recently opened messages, so going back and forth is instant. */
    private val bodyCache = object : LinkedHashMap<String, MailBody>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, MailBody>?) = size > 30
    }

    fun open(h: MailHeader) {
        if (h.folder == LOCAL_DRAFTS.fullName) {
            // A draft opens for writing, not reading.
            drafts.get(h.uid)?.let { compose(it.toDraft()) } ?: run { toast = "Koncept sa nenašiel"; refresh() }
            return
        }
        stack.add(Screen.Read(h))
        if (h.folder == LOCAL_SENT.fullName) {
            openJob?.cancel()
            showRemote = false
            val m = sent.get(h.uid)
            body = m?.toBody(h)
            bodyError = if (m == null) "Správa sa nenašla" else null
            return
        }
        val key = h.folder + "/" + h.uid
        val cached = bodyCache[key]
        body = cached; bodyError = null; showRemote = false
        openJob?.cancel()
        openJob = viewModelScope.launch {
            try {
                val b = cached ?: mail { it.read(h.folder, h.uid) }.also { bodyCache[key] = it }
                // A cached copy skips the server read, which is what marks IMAP mail as seen.
                if (cached != null && !h.seen && store.protocol == Protocol.IMAP) {
                    runCatching { mail { it.setSeen(h.folder, h.uid, true) } }
                }
                body = b
                updateHeader(h.uid) { it.copy(seen = true) }
                if (h.uid !in indexText) {
                    indexText = withContext(Dispatchers.IO) { index.put(h.uid, b); index.all() }
                }
                if (store.protocol == Protocol.POP3) store.popSeen = store.popSeen + h.uid
                Notifier.cancel(getApplication(), listOf(h.uid))
                if (h.uid in store.knownUnread) {
                    store.knownUnread = store.knownUnread - h.uid
                    withContext(Dispatchers.IO) { StudyWidget.update(getApplication()) } // its unread count
                }
            } catch (e: Exception) {
                bodyError = fail(e)
            }
        }
    }

    fun retryOpen() {
        val s = screen as? Screen.Read ?: return
        stack.removeAt(stack.lastIndex)
        open(s.header)
    }

    /** Opens a message from a notification (only the uid is known). */
    fun openFromNotification(uid: String) {
        val known = messages.firstOrNull { it.uid == uid }
        val h = known ?: MailHeader(uid, "INBOX", "", "", "", 0, true, false, false)
        if (folder.role != FolderRole.INBOX) selectFolder(folders.firstOrNull { it.role == FolderRole.INBOX } ?: INBOX)
        stack.removeAll { it !is Screen.Inbox }
        open(h)
    }

    fun toggleSeen(h: MailHeader) {
        if (isLocal(h.folder)) return
        val target = !h.seen
        updateHeader(h.uid) { it.copy(seen = target) }
        viewModelScope.launch {
            if (store.protocol == Protocol.POP3) {
                store.popSeen = if (target) store.popSeen + h.uid else store.popSeen - h.uid
                return@launch
            }
            runCatching { mail { it.setSeen(h.folder, h.uid, target) } }.onFailure {
                updateHeader(h.uid) { it.copy(seen = !target) }; toast = fail(it)
            }
        }
    }

    fun toggleFlag(h: MailHeader) {
        if (isLocal(h.folder)) return
        val target = !h.flagged
        updateHeader(h.uid) { it.copy(flagged = target) }
        viewModelScope.launch {
            runCatching { mail { it.setFlagged(h.folder, h.uid, target) } }.onFailure {
                updateHeader(h.uid) { it.copy(flagged = !target) }; toast = fail(it)
            }
        }
    }

    fun delete(h: MailHeader) {
        val before = messages
        messages = messages.filter { it.uid != h.uid }
        if (screen is Screen.Read) back()
        if (h.folder == LOCAL_SENT.fullName) {
            sent.remove(h.uid)
            toast = "Správa zmazaná"
            return
        }
        if (h.folder == LOCAL_DRAFTS.fullName) {
            drafts.remove(h.uid)
            toast = "Koncept zmazaný"
            return
        }
        viewModelScope.launch {
            runCatching { mail { it.delete(h.folder, h.uid) } }
                .onSuccess { toast = if (folder.role == FolderRole.TRASH || protocol == Protocol.POP3) "Správa zmazaná" else "Presunuté do koša" }
                .onFailure { messages = before; toast = fail(it) }
        }
    }

    fun saveAttachment(a: Attachment, onReady: (File) -> Unit) {
        val h = body?.header ?: return
        toast = "Sťahujem ${a.name}…"
        viewModelScope.launch {
            try {
                val dir = File(getApplication<Application>().cacheDir, "attachments/${h.uid.hashCode()}")
                val file = mail { it.saveAttachment(h.folder, h.uid, a.index, dir) }
                toast = null
                onReady(file)
            } catch (e: Exception) {
                toast = fail(e)
            }
        }
    }

    // --- writing ---

    fun compose(draft: Draft = Draft()) {
        stack.add(Screen.Write(draft))
    }

    fun reply(all: Boolean) {
        val b = body ?: return
        val h = b.header
        val to = Replies.to(b)
        val mine = senderOptions.map { it.lowercase() }
        val cc = if (all) (b.to + b.cc)
            .filter { e -> mine.none { e.lowercase().contains(it) } }
            .filter { !to.contains(it, ignoreCase = true) }
            .joinToString(", ") else ""
        compose(
            Draft(
                to = to,
                cc = cc,
                subject = Replies.prefixed("Re: ", h.subject),
                body = "\n\n" + Replies.quote(b),
                inReplyTo = b.messageId,
                references = Replies.references(b),
            )
        )
    }

    /** Forwards with the original attachments: they are downloaded first, then the draft opens. */
    fun forward() {
        val b = body ?: return
        val h = b.header
        val fmt = SimpleDateFormat("d. M. yyyy H:mm", Locale.forLanguageTag("sk"))
        val text = buildString {
            append("\n\n---------- Preposlaná správa ----------\n")
            append("Od: ${h.fromName} <${h.fromEmail}>\n")
            append("Dátum: ${fmt.format(Date(h.date))}\n")
            append("Predmet: ${h.subject}\n")
            if (b.to.isNotEmpty()) append("Komu: ${b.to.joinToString(", ")}\n")
            append("\n").append(b.plainText)
        }
        val base = Draft(subject = Replies.prefixed("Fwd: ", h.subject), body = text)
        if (b.attachments.isEmpty() || isLocal(h.folder)) {
            compose(base); return
        }
        toast = if (b.attachments.size == 1) "Pripravujem prílohu…" else "Pripravujem ${b.attachments.size} prílohy…"
        viewModelScope.launch {
            try {
                val dir = File(getApplication<Application>().cacheDir, "forward/${h.uid.hashCode()}")
                val atts = b.attachments.map { a ->
                    val f = mail { it.saveAttachment(h.folder, h.uid, a.index, dir) }
                    DraftAttachment(Uri.fromFile(f), a.name, f.length(), a.mimeType)
                }
                toast = null
                compose(base.copy(attachments = atts))
            } catch (e: Exception) {
                compose(base)
                toast = "Prílohy sa nepodarilo pripojiť: ${fail(e)}"
            }
        }
    }

    fun attachmentFor(uri: Uri): DraftAttachment {
        val cr = getApplication<Application>().contentResolver
        var name = "priloha"
        var size = 0L
        cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                name = c.getString(0) ?: name
                size = if (c.isNull(1)) 0 else c.getLong(1)
            }
        }
        return DraftAttachment(uri, name, size, cr.getType(uri) ?: "application/octet-stream")
    }

    // --- drafts ---

    /** Saves and discards run one at a time, so a late save can't bring back a discarded draft. */
    private val draftLock = Mutex()
    private val discarded = mutableSetOf<String>()

    /** Saves the draft on the phone (Koncepty); [onSaved] gets its id. */
    fun saveDraft(draft: Draft, from: String, announce: Boolean = false, onSaved: (String) -> Unit = {}) {
        viewModelScope.launch {
            val id = draftLock.withLock {
                if (draft.draftId != null && draft.draftId in discarded) return@launch
                withContext(Dispatchers.IO) { drafts.save(draft, from) }
            }
            onSaved(id)
            if (announce) toast = "Uložené do konceptov"
            if (folder.fullName == LOCAL_DRAFTS.fullName) refresh()
        }
    }

    fun discardDraft(id: String?) {
        if (id == null) return
        viewModelScope.launch {
            draftLock.withLock {
                discarded += id
                withContext(Dispatchers.IO) { drafts.remove(id) }
            }
            toast = "Správa zahodená"
            if (folder.fullName == LOCAL_DRAFTS.fullName) refresh()
        }
    }

    // --- sending ---

    /**
     * Takes the mail for sending and returns true if the writing screen can close. The mail is kept as
     * a draft first, then waits [UNDO_MS] so "Vrátiť späť" can take it back, then goes. If sending
     * fails, it stays in Koncepty.
     */
    fun send(draft: Draft, from: String): Boolean {
        val creds = store.credentials ?: return false
        val fromAddr = from.trim().ifBlank { "${creds.user}@student.ukf.sk" }
        when {
            draft.to.isBlank() -> { toast = "Doplň adresáta"; return false }
            draft.attachments.sumOf { it.size } > 14 * 1024 * 1024 -> { toast = "Prílohy sú väčšie ako 15 MB, server ich neprijme"; return false }
            pendingSend != null || sending -> { toast = "Chvíľu počkaj, odosiela sa predchádzajúca správa"; return false }
        }
        viewModelScope.launch {
            val saved = draftLock.withLock { withContext(Dispatchers.IO) { drafts.save(draft, fromAddr).let { drafts.get(it) } } }
            val d = saved?.toDraft() ?: draft
            pendingSend = PendingSend(d, fromAddr)
            sendJob = launch {
                kotlinx.coroutines.delay(UNDO_MS)
                pendingSend = null
                deliver(d, fromAddr)
            }
        }
        return true
    }

    /** "Vrátiť späť": the mail doesn't go and opens again for writing. */
    fun undoSend() {
        val p = pendingSend ?: return
        sendJob?.cancel()
        pendingSend = null
        compose(p.draft)
    }

    private suspend fun deliver(draft: Draft, fromAddr: String) {
        sending = true
        try {
            val cr = getApplication<Application>().contentResolver
            val files = withContext(Dispatchers.IO) {
                draft.attachments.map { a ->
                    val bytes = cr.openInputStream(a.uri)?.use { it.readBytes() } ?: throw IOException("Prílohu ${a.name} sa nedá načítať")
                    OutgoingAttachment(a.name, a.mimeType, bytes)
                }
            }
            mail {
                it.send(
                    OutgoingMail(
                        from = fromAddr, fromName = store.displayName,
                        to = draft.to, cc = draft.cc, subject = draft.subject, body = draft.body,
                        inReplyTo = draft.inReplyTo, references = draft.references, attachments = files,
                    )
                )
            }
            if (store.emailAddress.isNullOrBlank()) store.emailAddress = fromAddr
            val now = System.currentTimeMillis()
            withContext(Dispatchers.IO) {
                if (folders.any { it.fullName == LOCAL_SENT.fullName }) {
                    val id = "s$now"
                    sent.add(
                        SentMail(
                            id = id, date = now, from = fromAddr, fromName = store.displayName,
                            to = draft.to, cc = draft.cc, subject = draft.subject, body = draft.body,
                            attachments = draft.attachments.map { it.name to it.size },
                        )
                    )
                    index.put(mapOf(id to draft.body))
                } else {
                    sent.remember(draft.to, now); sent.remember(draft.cc, now)
                }
                draft.draftId?.let { drafts.remove(it) }
            }
            contacts = sent.contacts()
            indexText = withContext(Dispatchers.IO) { index.all() }
            toast = "Odoslané"
        } catch (e: Exception) {
            toast = fail(e).trimEnd('.') + ". Správa ostala v konceptoch."
        } finally {
            sending = false
            if (isLocal(folder.fullName) || folder.role == FolderRole.SENT) refresh()
        }
    }

    // --- local Drafts folder ---

    private fun SavedDraft.toHeader(): MailHeader {
        val first = Recipients.split(to).firstOrNull()
        val more = Recipients.split("$to,$cc").size - 1
        return MailHeader(
            uid = id, folder = LOCAL_DRAFTS.fullName,
            fromName = first?.let { "Pre: " + Recipients.display(it) + if (more > 0) " +$more" else "" } ?: "Koncept bez adresáta",
            fromEmail = first?.let { Recipients.email(it) }.orEmpty(),
            subject = subject.ifBlank { body.trim().lineSequence().firstOrNull()?.take(80)?.ifBlank { null } ?: "(bez predmetu)" },
            date = updated, seen = true, flagged = false, hasAttachments = attachments.isNotEmpty(),
        )
    }

    // --- local Sent folder ---

    /** List row: shows who it went to, like other mail apps do in Sent. */
    private fun SentMail.toHeader(): MailHeader {
        val first = Recipients.split(to).firstOrNull()
        val email = first?.let { Recipients.email(it) }.orEmpty()
        val name = first?.let { Recipients.display(it) } ?: to
        val more = (Recipients.split("$to,$cc").size - 1).coerceAtLeast(0)
        return MailHeader(
            uid = id, folder = LOCAL_SENT.fullName,
            fromName = "Pre: $name" + if (more > 0) " +$more" else "",
            fromEmail = email,
            subject = subject.ifBlank { "(bez predmetu)" }, date = date,
            seen = true, flagged = false, hasAttachments = attachments.isNotEmpty(),
        )
    }

    /** Reading view: from me, to them; replying goes to the recipients. */
    private fun SentMail.toBody(listHeader: MailHeader): MailBody {
        val split = { s: String -> Recipients.split(s) }
        val text = buildString {
            append(body)
            if (attachments.isNotEmpty()) {
                append("\n\n— Prílohy (neuložené v telefóne): ")
                append(attachments.joinToString(", ") { (n, s) -> "$n (${s / 1024} kB)" })
            }
        }
        return MailBody(
            header = listHeader.copy(fromName = fromName?.ifBlank { null } ?: from, fromEmail = from),
            to = split(to), cc = split(cc), replyTo = to, messageId = null, references = null,
            html = com.ukfmail.app.mail.BodyParser.plainToHtml(text), plainText = body,
            hasRemoteContent = false, attachments = emptyList(),
        )
    }

    // --- navigation ---

    fun back(): Boolean {
        if (stack.size <= 1) return false
        stack.removeAt(stack.lastIndex)
        if (screen is Screen.Inbox) {
            body = null
            openJob?.cancel()
        }
        return true
    }

    companion object {
        /** How long "Vrátiť späť" is offered after tapping Odoslať. */
        const val UNDO_MS = 5_000L
    }

    override fun onCleared() {
        val s = service
        service = null
        Thread { runCatching { s?.close() } }.start()
    }
}
