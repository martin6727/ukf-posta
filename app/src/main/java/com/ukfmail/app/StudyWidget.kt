package com.ukfmail.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.SizeF
import android.view.View
import android.widget.RemoteViews
import com.ukfmail.app.ais.AisRepo
import com.ukfmail.app.ais.Lesson
import com.ukfmail.app.events.MailEventStore
import com.ukfmail.app.events.MyPlanStore
import com.ukfmail.app.events.Plans
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Home screen widget: the lesson on now (with a progress bar) or the next one, cancellations from mail
 * left out, and unread mail. Three sizes: small (2×1), medium (3–4×1) and large (2 rows and more, with
 * the rest of that day). Redraws after background checks, at lesson start and end, and every few
 * minutes while a lesson is on.
 */
class StudyWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = later(context)

    /** Resized: below Android 12 the app picks the layout itself, by the size the launcher reports. */
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = later(context)

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_TICK) later(context)
    }

    /** Reading the timetable files off the main thread. */
    private fun later(context: Context) {
        val pending = goAsync()
        Thread {
            try { update(context) } finally { pending.finish() }
        }.start()
    }

    /** What the widget shows, worked out once for all sizes. */
    private class State(
        val signedIn: Boolean,
        val lesson: Lesson?,
        val on: Boolean,
        /** 0..1000 of the lesson that's on. */
        val progress: Int,
        val whenText: String,
        /** The lessons after the shown one, the same day. */
        val rest: List<Lesson>,
        val unread: Int,
    )

    companion object {
        private const val ACTION_TICK = "com.ukfmail.app.WIDGET_TICK"
        private val sk = Locale.forLanguageTag("sk")
        private val hm = DateTimeFormatter.ofPattern("H:mm")

        /** Redraws all widgets; safe to call from any thread, does nothing if none are placed. */
        fun update(context: Context) {
            val ctx = context.applicationContext
            val manager = AppWidgetManager.getInstance(ctx)
            val ids = manager.getAppWidgetIds(ComponentName(ctx, StudyWidget::class.java))
            if (ids.isEmpty()) return
            val now = LocalDateTime.now()
            val s = state(ctx, now)

            for (id in ids) {
                val views = if (Build.VERSION.SDK_INT >= 31) {
                    // The launcher picks the biggest layout that fits, and switches as the widget is resized.
                    RemoteViews(
                        mapOf(
                            SizeF(100f, 40f) to build(ctx, R.layout.widget_small, s),
                            SizeF(200f, 95f) to build(ctx, R.layout.widget_study, s),
                            SizeF(200f, 170f) to build(ctx, R.layout.widget_large, s),
                        )
                    )
                } else {
                    val o = manager.getAppWidgetOptions(id)
                    val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH)
                    val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).takeIf { it > 0 }
                        ?: o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT)
                    val layout = when {
                        w in 1 until 200 -> R.layout.widget_small
                        h >= 170 -> R.layout.widget_large
                        h in 1 until 95 -> R.layout.widget_small // wide but one short row
                        else -> R.layout.widget_study
                    }
                    build(ctx, layout, s)
                }
                manager.updateAppWidget(id, views)
            }

            // Next redraw: every 5 minutes while a lesson is on (for the bar), else when the next one starts.
            val next = when {
                s.lesson == null -> now.plusHours(6)
                s.on -> minOf(now.plusMinutes(5), s.lesson.end.plusSeconds(20))
                else -> minOf(s.lesson.start.plusSeconds(20), now.plusHours(6))
            }
            scheduleTick(ctx, next)
        }

        private fun state(ctx: Context, now: LocalDateTime): State {
            val store = Store(ctx)
            val unread = store.knownUnread.size
            if (store.credentials == null) return State(false, null, false, 0, "UKF Pošta", emptyList(), 0)
            val found = runCatching { nextLesson(ctx, store, now) }.getOrNull()
                ?: return State(true, null, false, 0, "Rozvrh", emptyList(), unread)
            val (l, rest) = found
            val on = !l.start.isAfter(now)
            val progress = if (on) {
                val total = Duration.between(l.start, l.end).seconds.coerceAtLeast(1)
                (Duration.between(l.start, now).seconds * 1000 / total).toInt().coerceIn(0, 1000)
            } else 0
            return State(true, l, on, progress, whenText(l, on, now), rest, unread)
        }

        private fun build(ctx: Context, layout: Int, s: State): RemoteViews {
            val v = RemoteViews(ctx.packageName, layout)
            val small = layout == R.layout.widget_small
            when {
                !s.signedIn -> {
                    v.setTextViewText(R.id.widget_when, "UKF Pošta")
                    v.setTextViewText(R.id.widget_title, "Prihlás sa v appke")
                    if (!small) v.setTextViewText(R.id.widget_sub, "")
                }
                s.lesson == null -> {
                    v.setTextViewText(R.id.widget_when, "Rozvrh")
                    v.setTextViewText(R.id.widget_title, if (small) "Voľno" else "Tento týždeň už nemáš žiadnu hodinu")
                    if (!small) v.setTextViewText(R.id.widget_sub, "Nový semester sa načíta po otvorení rozvrhu")
                }
                else -> {
                    // The small one has no line for the room, so it goes with the time ("… · C-203").
                    val room = s.lesson.room?.takeIf { small && it.isNotBlank() }?.let { " · $it" }.orEmpty()
                    v.setTextViewText(R.id.widget_when, s.whenText + room)
                    v.setTextViewText(R.id.widget_title, s.lesson.title)
                    if (!small) v.setTextViewText(R.id.widget_sub, listOfNotNull(s.lesson.room, s.lesson.teacher).filter { it.isNotBlank() }.joinToString(" · "))
                }
            }
            v.setViewVisibility(R.id.widget_progress, if (s.on) View.VISIBLE else View.GONE)
            v.setProgressBar(R.id.widget_progress, 1000, s.progress, false)

            v.setViewVisibility(R.id.widget_mail, if (s.signedIn && s.unread > 0) View.VISIBLE else View.GONE)
            v.setTextViewText(R.id.widget_mail, s.unread.toString())

            if (layout == R.layout.widget_large) {
                val rows = listOf(
                    Triple(R.id.widget_row1, R.id.widget_row1_time, R.id.widget_row1_title) to R.id.widget_row1_room,
                    Triple(R.id.widget_row2, R.id.widget_row2_time, R.id.widget_row2_title) to R.id.widget_row2_room,
                    Triple(R.id.widget_row3, R.id.widget_row3_time, R.id.widget_row3_title) to R.id.widget_row3_room,
                    Triple(R.id.widget_row4, R.id.widget_row4_time, R.id.widget_row4_title) to R.id.widget_row4_room,
                )
                v.setViewVisibility(R.id.widget_rest_title, if (s.rest.isEmpty()) View.GONE else View.VISIBLE)
                if (s.rest.isNotEmpty()) {
                    val day = s.lesson?.start?.toLocalDate()
                    v.setTextViewText(R.id.widget_rest_title, if (day == LocalDate.now()) "Ďalej dnes" else "Ďalej v ten deň")
                }
                rows.forEachIndexed { i, (ids, roomId) ->
                    val l = s.rest.getOrNull(i)
                    v.setViewVisibility(ids.first, if (l == null) View.GONE else View.VISIBLE)
                    if (l != null) {
                        v.setTextViewText(ids.second, hm.format(l.start))
                        v.setTextViewText(ids.third, l.title)
                        v.setTextViewText(roomId, l.room.orEmpty())
                    }
                }
            }

            v.setOnClickPendingIntent(R.id.widget_root, open(ctx, MainActivity.TAB_SCHEDULE, 1))
            v.setOnClickPendingIntent(R.id.widget_mail, open(ctx, "mail", 2))
            return v
        }

        /**
         * The lesson on now or the next one, up to a week ahead, and the lessons after it that day.
         * Lessons cancelled by mail (or on a day off) or crossed out by the user are left out.
         */
        private fun nextLesson(ctx: Context, store: Store, now: LocalDateTime): Pair<Lesson, List<Lesson>>? {
            val data = AisRepo(ctx).cached(store.aisSheet) ?: return null
            val events = MailEventStore(ctx).events()
            val mine = MyPlanStore(ctx).load()
            val today = LocalDate.now()
            for (i in 0..7) {
                val d = today.plusDays(i.toLong())
                val day = Plans.day(d, data.timetable.lessons(d, d), events, mine).lessons
                    .filter { !it.cancelled }.map { it.lesson }.sortedBy { it.start }
                val idx = day.indexOfFirst { it.end.isAfter(now) }
                if (idx < 0) continue
                return day[idx] to day.drop(idx + 1)
            }
            return null
        }

        private fun whenText(l: Lesson, on: Boolean, now: LocalDateTime): String {
            if (on) {
                val left = Duration.between(now, l.end).toMinutes().coerceAtLeast(1)
                return "Teraz · ešte ${minutes(left)}"
            }
            val inMin = Duration.between(now, l.start).toMinutes()
            if (inMin in 0..59) return "O ${minutes(inMin.coerceAtLeast(1))} · ${hm.format(l.start)}"
            val day = when (l.start.toLocalDate()) {
                now.toLocalDate() -> "Dnes"
                now.toLocalDate().plusDays(1) -> "Zajtra"
                else -> l.start.dayOfWeek.getDisplayName(TextStyle.FULL_STANDALONE, sk).replaceFirstChar { it.uppercase() }
            }
            return "$day o ${hm.format(l.start)}"
        }

        private fun minutes(n: Long) = if (n >= 60) "${n / 60} h ${n % 60} min" else "$n min"

        private fun open(ctx: Context, tab: String, code: Int) = PendingIntent.getActivity(
            ctx, 700 + code,
            Intent(ctx, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        private fun scheduleTick(ctx: Context, at: LocalDateTime) {
            val am = ctx.getSystemService(AlarmManager::class.java) ?: return
            val pi = PendingIntent.getBroadcast(
                ctx, 0, Intent(ctx, StudyWidget::class.java).setAction(ACTION_TICK),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            // Inexact on purpose: a minute or two late is fine, needs no special permission and spares the battery.
            am.set(AlarmManager.RTC, at.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(), pi)
        }
    }
}
