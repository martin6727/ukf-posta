package com.ukfmail.app

import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Drafts, suggestions from senders, the search index and the widget, on a real Android. */
@RunWith(AndroidJUnit4::class)
class LocalStoresTest {
    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext

    @Before @After fun clean() {
        DraftStore(ctx).clear(); SentStore(ctx).clear(); MailIndex(ctx).clear()
    }

    @Test fun draftKeepsTextAndCopiesAttachments() {
        val src = File(ctx.cacheDir, "test-priloha.txt").apply { writeText("ahoj") }
        val store = DraftStore(ctx)
        val d = Draft(to = "Eva <eva@example.com>", subject = "Test", body = "Text",
            attachments = listOf(DraftAttachment(Uri.fromFile(src), "priloha.txt", 4, "text/plain")), draftId = "d1")
        assertEquals("d1", store.save(d, "ja@student.ukf.sk"))
        src.delete() // the draft has its own copy
        val back = store.get("d1")!!
        assertEquals("Text", back.body)
        assertEquals(1, back.attachments.size)
        assertEquals("ahoj", ctx.contentResolver.openInputStream(back.attachments[0].uri)!!.bufferedReader().readText())
        // Saving again with the attachment removed updates the same draft and deletes the copy.
        store.save(back.toDraft().copy(attachments = emptyList(), body = "Text 2"), "ja@student.ukf.sk")
        assertEquals(1, store.all().size)
        assertEquals("Text 2", store.get("d1")!!.body)
        assertTrue(store.get("d1")!!.attachments.isEmpty())
        store.remove("d1")
        assertNull(store.get("d1"))
    }

    @Test fun sendersBecomeSuggestionsAfterPeopleWrittenTo() {
        val s = SentStore(ctx)
        s.remember("Eva Malá <eva@example.com>", 100)
        s.rememberSenders(
            listOf(
                Triple("Ema Nová", "ema@example.com", 200L),
                Triple("AiS2", "neodpovedat_ais@ukf.sk", 300L),
                Triple("Ja", "ja@student.ukf.sk", 300L),
            ),
            own = listOf("ja@student.ukf.sk"),
        )
        val got = SentStore.suggest(s.contacts(), "e").map { it.email }
        assertEquals(listOf("eva@example.com", "ema@example.com"), got)
    }

    @Test fun searchIndexIsFoldedAndKept() {
        val i = MailIndex(ctx)
        i.put(mapOf("42" to "Skúška z Databáz bude v utorok"))
        assertTrue(i.all()["42"]!!.contains("skuska z databaz"))
        i.remove("42")
        assertTrue(i.all().isEmpty())
    }

    @Test fun widgetUpdateWithoutWidgetsDoesNothing() {
        StudyWidget.update(ctx) // must not throw when no widget is placed
    }
}
