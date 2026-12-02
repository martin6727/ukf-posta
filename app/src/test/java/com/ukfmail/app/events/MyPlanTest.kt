package com.ukfmail.app.events

import com.ukfmail.app.ais.AisRepo
import com.ukfmail.app.ais.Lesson
import java.time.LocalDate
import java.time.LocalDateTime
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MyPlanTest {
    private fun lesson(date: String, title: String = "Databázové systémy", kind: String? = "Prednáška", at: String = "09:00", room: String = "A-312") =
        Lesson(title, kind, room, "Novák", LocalDateTime.parse("${date}T$at"), LocalDateTime.parse("${date}T$at").plusMinutes(90))

    private val l = lesson("2026-12-07")

    @Test fun noteBelongsToOneDateOnly() {
        val p = MyPlan().withNote(l, " Priniesť zadanie ")
        assertEquals("Priniesť zadanie", p.note(l))
        assertNull(p.note(lesson("2026-12-14")))
        assertEquals("Priniesť zadanie", p.note(lesson("2026-12-07", room = "B-1"))) // moved rooms, same lesson
        assertTrue(p.withNote(l, "  ").isEmpty)
    }

    @Test fun removedUntilSemesterEnd() {
        val p = MyPlan().strike(l).removeToSemesterEnd(l)
        assertTrue(p.struck.isEmpty())
        assertFalse(p.isRemoved(lesson("2026-11-30"))) // before it was crossed out
        assertTrue(p.isRemoved(l))
        assertTrue(p.isRemoved(lesson("2027-02-08")))
        assertFalse(p.isRemoved(lesson("2027-02-15"))) // summer semester
        assertFalse(p.isRemoved(lesson("2026-12-14", kind = "Cvičenie")))
        assertFalse(p.isRemoved(lesson("2026-12-14", at = "11:00")))
        // Can be put back from any later week.
        assertTrue(p.restore(lesson("2026-12-14")).isEmpty)
    }

    @Test fun semesterEnds() {
        fun end(s: String) = AisRepo.semesterEnd(LocalDate.parse(s)).toString()
        assertEquals("2027-02-14", end("2026-09-21"))
        assertEquals("2027-02-14", end("2027-01-10"))
        assertEquals("2027-02-14", end("2027-02-14"))
        assertEquals("2027-08-31", end("2027-02-15"))
    }

    @Test fun planOfDay() {
        val other = lesson("2026-12-07", "Siete", at = "13:00")
        val third = lesson("2026-12-07", "Angličtina", at = "15:00")
        val date = LocalDate.parse("2026-12-07")
        val mine = MyPlan().removeToSemesterEnd(l).strike(other).withNote(third, "Test").withDayNote(date, "Kvety")
        val day = Plans.day(date, listOf(l, other, third), emptyList(), mine)
        assertEquals(listOf(other, third), day.lessons.map { it.lesson })
        assertTrue(day.lessons[0].cancelled)
        assertFalse(day.lessons[1].cancelled)
        assertEquals("Test", day.lessons[1].note)
        assertEquals(listOf(l), day.removed)
        assertEquals("Kvety", day.myNote)
    }

    @Test fun mailAboutRemovedLessonIsNotShownAgain() {
        val c = StudyEvent(
            EventKind.CANCELLED, LocalDate.parse("2026-12-07"), title = "Odpadá výučba",
            subjectHint = "Databázové systémy", snippet = "", mailUid = "m", mailSubject = "",
        )
        val day = Plans.day(LocalDate.parse("2026-12-07"), listOf(l), listOf(c), MyPlan().removeToSemesterEnd(l))
        assertTrue(day.lessons.isEmpty())
        assertTrue(day.notes.isEmpty())
    }

    @Test fun jsonRoundTrip() {
        val p = MyPlan().withNote(l, "Riadok 1\nRiadok „2“").strike(l)
            .withDayNote(LocalDate.parse("2026-12-24"), "Vianoce").removeToSemesterEnd(lesson("2026-12-08"))
        assertEquals(p, MyPlan.fromJson(JSONObject(p.toJson().toString())))
        assertTrue(MyPlan.fromJson(JSONObject()).isEmpty)
    }

    @Test fun typedDates() {
        val today = LocalDate.parse("2026-12-02")
        fun p(s: String) = DateSearch.parse(s, today)?.toString()
        assertEquals("2026-12-15", p("15.12."))
        assertEquals("2026-12-15", p("15. 12"))
        assertEquals("2027-03-05", p("5.3"))
        assertEquals("2026-10-01", p("1/10"))
        assertEquals("2028-03-05", p("5. 3. 2028"))
        assertEquals("2027-03-05", p("05.03.27"))
        assertEquals("2026-12-15", p("2026-12-15"))
        assertNull(p("31.2."))
        assertNull(p("15"))
        assertNull(p(""))
        assertEquals("2026-10-01", DateSearch.parse("1.10.", LocalDate.parse("2027-04-01"))?.toString())
    }
}
