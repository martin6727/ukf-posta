package com.ukfmail.app.events

import android.content.Context
import com.ukfmail.app.ais.AisRepo
import com.ukfmail.app.ais.Lesson
import java.io.File
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/** A weekly lesson the user crossed out, from [from] to [until] (both inclusive). */
data class RemovedLesson(val key: String, val from: LocalDate, val until: LocalDate)

/** What the user added to the timetable: notes on lessons and days, and crossed-out lessons. */
data class MyPlan(
    /** By [on]. */
    val lessonNotes: Map<String, String> = emptyMap(),
    val dayNotes: Map<LocalDate, String> = emptyMap(),
    /** Single lessons crossed out, by [on]. */
    val struck: Set<String> = emptySet(),
    val removed: List<RemovedLesson> = emptyList(),
) {
    val isEmpty get() = lessonNotes.isEmpty() && dayNotes.isEmpty() && struck.isEmpty() && removed.isEmpty()

    fun note(l: Lesson): String? = lessonNotes[on(l)]
    fun isStruck(l: Lesson) = on(l) in struck
    fun isRemoved(l: Lesson): Boolean = removed.any { it.covers(l) }

    /** A blank text removes the note. */
    fun withNote(l: Lesson, text: String) = copy(lessonNotes = lessonNotes.put(on(l), text))
    fun withDayNote(d: LocalDate, text: String) = copy(dayNotes = dayNotes.put(d, text))

    fun strike(l: Lesson) = copy(struck = struck + on(l))

    /** Crosses out this lesson and the same one every following week of the semester. */
    fun removeToSemesterEnd(l: Lesson): MyPlan {
        val from = l.start.toLocalDate()
        return copy(
            struck = struck - on(l),
            removed = removed + RemovedLesson(weekly(l), from, AisRepo.semesterEnd(from)),
        )
    }

    /** Puts the lesson back, however it was crossed out. */
    fun restore(l: Lesson) = copy(struck = struck - on(l), removed = removed.filterNot { it.covers(l) })

    private fun RemovedLesson.covers(l: Lesson): Boolean {
        val d = l.start.toLocalDate()
        return key == weekly(l) && !d.isBefore(from) && !d.isAfter(until)
    }

    private fun <K> Map<K, String>.put(k: K, text: String): Map<K, String> =
        if (text.isBlank()) this - k else this + (k to text.trim())

    fun toJson(): JSONObject = JSONObject()
        .put("lessonNotes", texts(lessonNotes))
        .put("dayNotes", texts(dayNotes))
        .put("struck", JSONArray(struck.toList()))
        .put("removed", JSONArray().apply {
            removed.forEach { put(JSONObject().put("key", it.key).put("from", it.from.toString()).put("until", it.until.toString())) }
        })

    private fun texts(m: Map<*, String>) = JSONObject().apply { m.forEach { (k, v) -> put(k.toString(), v) } }

    companion object {
        /** The same lesson in every week. AiS2 sends no id, and the room or teacher may change in between. */
        private fun weekly(l: Lesson) = listOf(l.start.dayOfWeek.value, l.start.toLocalTime(), l.title, l.kind.orEmpty()).joinToString("|")

        /** One lesson on one date. */
        private fun on(l: Lesson) = "${l.start.toLocalDate()}|${weekly(l)}"

        fun fromJson(o: JSONObject): MyPlan {
            fun texts(name: String) = o.optJSONObject(name)?.let { t -> t.keys().asSequence().associateWith { t.getString(it) } }.orEmpty()
            val struck = o.optJSONArray("struck") ?: JSONArray()
            val removed = o.optJSONArray("removed") ?: JSONArray()
            return MyPlan(
                lessonNotes = texts("lessonNotes"),
                dayNotes = texts("dayNotes").mapKeys { LocalDate.parse(it.key) },
                struck = (0 until struck.length()).map { struck.getString(it) }.toSet(),
                removed = (0 until removed.length()).map { i ->
                    removed.getJSONObject(i).let {
                        RemovedLesson(it.getString("key"), LocalDate.parse(it.getString("from")), LocalDate.parse(it.getString("until")))
                    }
                },
            )
        }
    }
}

/** [MyPlan] in one file on the phone. */
class MyPlanStore(context: Context) {
    private val file = File(context.filesDir, "my-plan.json")

    fun load(): MyPlan = runCatching { MyPlan.fromJson(JSONObject(file.readText())) }.getOrNull() ?: MyPlan()

    fun save(plan: MyPlan) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(plan.toJson().toString())
        if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
    }

    fun clear() { file.delete() }
}

/** Reads a typed date: "15.12.", "15. 12. 2026", "15/12" or "2026-12-15". */
object DateSearch {
    private val DAY_MONTH = Regex("""^(\d{1,2})\s*[./\- ]\s*(\d{1,2})\s*[./\- ]?\s*(\d{4}|\d{2})?$""")

    /** Without a year, the date in the school year (September to August) that [today] is in. */
    fun parse(text: String, today: LocalDate): LocalDate? {
        val t = text.trim()
        runCatching { LocalDate.parse(t) }.getOrNull()?.let { return it }
        val (d, m, y) = DAY_MONTH.find(t)?.destructured ?: return null
        val month = m.toInt()
        val year = when (y.length) {
            0 -> (if (today.monthValue >= 9) today.year else today.year - 1) + (if (month >= 9) 0 else 1)
            2 -> 2000 + y.toInt()
            else -> y.toInt()
        }
        return runCatching { LocalDate.of(year, month, d.toInt()) }.getOrNull()
    }
}
