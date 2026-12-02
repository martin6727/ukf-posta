package com.ukfmail.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.EventBusy
import androidx.compose.material.icons.outlined.EventRepeat
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ukfmail.app.ais.Lesson
import com.ukfmail.app.ais.Timetable
import com.ukfmail.app.events.DateSearch
import com.ukfmail.app.events.Holidays
import com.ukfmail.app.events.MyPlan
import com.ukfmail.app.events.PlannedLesson
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val sk = Locale.forLanguageTag("sk")
private val HM = DateTimeFormatter.ofPattern("H:mm")
private val LONG_DAY = DateTimeFormatter.ofPattern("EEEE d. MMMM", sk)
private val DAY = DateTimeFormatter.ofPattern("d. MMMM", sk)
private val MONTH = DateTimeFormatter.ofPattern("LLLL yyyy", sk)

private fun String.cap() = replaceFirstChar { it.uppercase() }

/** The bottom sheet used across the app, scrolling and kept above the keyboard. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Sheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).navigationBarsPadding().imePadding().padding(bottom = 16.dp),
            content = content,
        )
    }
}

/** A held lesson: its note, and crossing it out or putting it back. */
@Composable
fun LessonSheet(
    planned: PlannedLesson,
    onNote: (String) -> Unit,
    onStrike: () -> Unit,
    onRemove: () -> Unit,
    onRestore: () -> Unit,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(planned.note.orEmpty()) }
    var askRemove by remember { mutableStateOf(false) }
    // Swiping the sheet away must not lose what was typed.
    Sheet(onDismiss = { if (text.isNotBlank() && text.trim() != planned.note) onNote(text); onDismiss() }) {
        LessonEditor(
            planned, text, { text = it },
            onSave = { onNote(text); onDismiss() },
            onStrike = { onStrike(); onDismiss() },
            onRemove = { askRemove = true },
            onRestore = { onRestore(); onDismiss() },
        )
    }
    if (askRemove) {
        AlertDialog(
            onDismissRequest = { askRemove = false },
            title = { Text("Vyškrtnúť do konca semestra?") },
            text = {
                Text(
                    "${planned.lesson.title}\nOd ${DAY.format(planned.lesson.start)} sa v rozvrhu nebude zobrazovať. Vrátiť ju môžeš pod hodinami v ten istý deň v týždni.",
                    fontSize = 14.sp,
                )
            },
            confirmButton = { TextButton(onClick = { askRemove = false; onRemove(); onDismiss() }) { Text("Vyškrtnúť", color = Rose) } },
            dismissButton = { TextButton(onClick = { askRemove = false }) { Text("Nechať") } },
        )
    }
}

@Composable
internal fun LessonEditor(
    planned: PlannedLesson,
    text: String,
    onText: (String) -> Unit,
    onSave: () -> Unit,
    onStrike: () -> Unit,
    onRemove: () -> Unit,
    onRestore: () -> Unit,
) {
    val l = planned.lesson
    SheetHead(l.start.toLocalDate(), l.title, "${LONG_DAY.format(l.start).cap()} · ${l.start.format(HM)} – ${l.end.format(HM)}")
    Spacer(Modifier.height(18.dp))
    NoteField("Oznam k hodine", "napr. priniesť zadanie, písomka…", text, onText)
    Spacer(Modifier.height(12.dp))
    SaveButton(text, planned.note, onSave)
    Spacer(Modifier.height(14.dp))
    GradientRule()
    Spacer(Modifier.height(6.dp))
    if (planned.struck) ActionRow(Icons.AutoMirrored.Outlined.Undo, Emerald, "Vrátiť hodinu", "Hodina znova bude", onRestore)
    else ActionRow(Icons.Outlined.EventBusy, Rose, "Vyškrtnúť túto hodinu", "Iba ${DAY.format(l.start)}, ostane prečiarknutá", onStrike)
    ActionRow(Icons.Outlined.EventRepeat, Rose, "Vyškrtnúť do konca semestra", "Od ${DAY.format(l.start)} zmizne z rozvrhu", onRemove)
}

/** The user's note for a whole day. */
@Composable
fun DayNoteSheet(date: LocalDate, note: String?, onNote: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(note.orEmpty()) }
    Sheet(onDismiss = { if (text.isNotBlank() && text.trim() != note) onNote(text); onDismiss() }) {
        DayNoteEditor(date, text, { text = it }, note) { onNote(text); onDismiss() }
    }
}

@Composable
internal fun DayNoteEditor(date: LocalDate, text: String, onText: (String) -> Unit, saved: String?, onSave: () -> Unit) {
    SheetHead(date, "Poznámka k dňu", DateTimeFormatter.ofPattern("EEEE d. MMMM yyyy", sk).format(date).cap())
    Spacer(Modifier.height(18.dp))
    NoteField("Poznámka", "Čo si chceš v tento deň pamätať", text, onText)
    Spacer(Modifier.height(12.dp))
    SaveButton(text, saved, onSave)
}

/** Finds a date by typing it or in a month calendar, to see that day or write a note into it. */
@Composable
fun DateSheet(
    timetable: Timetable,
    mine: MyPlan,
    selected: LocalDate,
    today: LocalDate,
    onShow: (LocalDate) -> Unit,
    onNote: (LocalDate) -> Unit,
    onDismiss: () -> Unit,
) {
    Sheet(onDismiss) { DateFinder(timetable, mine, selected, today, onShow, onNote) }
}

@Composable
internal fun DateFinder(
    timetable: Timetable,
    mine: MyPlan,
    selected: LocalDate,
    today: LocalDate,
    onShow: (LocalDate) -> Unit,
    onNote: (LocalDate) -> Unit,
) {
    var date by remember { mutableStateOf(selected) }
    var month by remember { mutableStateOf(YearMonth.from(selected)) }
    var query by remember { mutableStateOf("") }
    val lessons = remember(timetable, mine, month) {
        timetable.lessons(month.atDay(1), month.atEndOfMonth()).filterNot(mine::isRemoved).groupBy { it.start.toLocalDate() }
    }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant

    Text("Vyhľadať dátum", fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(14.dp))
    OutlinedTextField(
        query,
        { q ->
            query = q
            DateSearch.parse(q, today)?.let { date = it; month = YearMonth.from(it) }
        },
        placeholder = { Text("Napíš dátum, napr. 15. 12.") },
        leadingIcon = { Icon(Icons.Outlined.Search, null) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { if (DateSearch.parse(query, today) != null) onShow(date) }),
        shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(14.dp))

    Row(verticalAlignment = Alignment.CenterVertically) {
        GlassButton(Icons.AutoMirrored.Outlined.KeyboardArrowLeft, "Predchádzajúci mesiac", { month = month.minusMonths(1) }, size = 36.dp)
        Text(
            MONTH.format(month).cap(), Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 16.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        GlassButton(Icons.AutoMirrored.Outlined.KeyboardArrowRight, "Ďalší mesiac", { month = month.plusMonths(1) }, size = 36.dp)
    }
    Spacer(Modifier.height(10.dp))
    Row {
        DayOfWeek.entries.forEach { d ->
            Text(
                d.getDisplayName(TextStyle.SHORT, sk).take(2).cap(), Modifier.weight(1f), fontSize = 12.sp, color = muted,
                fontWeight = FontWeight.Medium, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            )
        }
    }
    Spacer(Modifier.height(4.dp))
    val first = month.atDay(1).with(DayOfWeek.MONDAY)
    // Always six weeks, so the buttons don't jump between months.
    repeat(6) { w ->
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(7) { i ->
                val d = first.plusDays(w * 7L + i)
                if (YearMonth.from(d) == month) {
                    DayCell(
                        d, isSelected = d == date, isToday = d == today,
                        hasLessons = lessons[d] != null,
                        off = Holidays.on(d).isNotEmpty(),
                        noted = d in mine.dayNotes || lessons[d].orEmpty().any { mine.note(it) != null },
                        modifier = Modifier.weight(1f),
                    ) { date = d }
                } else Spacer(Modifier.weight(1f).height(46.dp))
            }
        }
    }
    Spacer(Modifier.height(12.dp))

    Text(DateTimeFormatter.ofPattern("EEEE d. MMMM yyyy", sk).format(date).cap(), fontWeight = FontWeight.Bold, fontSize = 16.sp)
    val day = lessons[date].orEmpty().filterNot(mine::isStruck)
    Text(
        when {
            YearMonth.from(date) != month -> relativeDay(date, today).cap()
            Holidays.on(date).isNotEmpty() -> Holidays.on(date).first().title
            day.isEmpty() -> "Žiadna hodina"
            else -> "${day.size} ${lessonWord(day.size)} · ${day.first().start.format(HM)} – ${day.maxOf { it.end }.format(HM)}"
        },
        fontSize = 13.5.sp, color = muted,
    )
    mine.dayNotes[date]?.let {
        Spacer(Modifier.height(8.dp))
        MyNote(it, maxLines = 3)
    }
    Spacer(Modifier.height(16.dp))
    GradientButton(onClick = { onShow(date) }, modifier = Modifier.fillMaxWidth().height(52.dp)) {
        Text("Ukázať tento deň", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
    Spacer(Modifier.height(10.dp))
    OutlinedButton(onClick = { onNote(date) }, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().height(48.dp)) {
        Icon(Icons.Outlined.EditNote, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(if (date in mine.dayNotes) "Upraviť poznámku" else "Napísať poznámku", fontSize = 15.sp)
    }
}

@Composable
private fun DayCell(
    d: LocalDate, isSelected: Boolean, isToday: Boolean, hasLessons: Boolean, off: Boolean, noted: Boolean,
    modifier: Modifier, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier.height(46.dp).clip(shape)
            .then(if (isSelected) Modifier.background(Brush.linearGradient(listOf(Indigo, Violet, Pink))) else Modifier)
            .then(if (isToday && !isSelected) Modifier.border(1.5.dp, Indigo.copy(alpha = 0.6f), shape) else Modifier)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            d.dayOfMonth.toString(), fontSize = 15.sp, lineHeight = 19.sp,
            fontWeight = if (hasLessons || isSelected) FontWeight.Bold else FontWeight.Normal,
            color = when {
                isSelected -> Color.White
                hasLessons -> MaterialTheme.colorScheme.onSurface
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
        )
        Spacer(Modifier.height(3.dp))
        Row(Modifier.height(4.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            if (hasLessons) Box(Modifier.size(4.dp).clip(CircleShape).background(if (isSelected) Color.White else Indigo))
            if (off) Box(Modifier.size(4.dp).clip(CircleShape).background(if (isSelected) Color.White else Pink))
            if (noted) Box(Modifier.size(4.dp).clip(CircleShape).background(if (isSelected) Color.White else Amber))
        }
    }
}

fun lessonWord(n: Int) = when (n) { 1 -> "hodina"; in 2..4 -> "hodiny"; else -> "hodín" }

/** The user's own note, as shown on a lesson and on a day. */
@Composable
fun MyNote(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Amber.copy(alpha = 0.14f)).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(Icons.Outlined.EditNote, null, Modifier.padding(top = 1.dp).size(17.dp), tint = Amber)
        Spacer(Modifier.width(7.dp))
        Text(text, fontSize = 13.5.sp, lineHeight = 19.sp, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

/** A lesson crossed out to the end of the semester, below the day's lessons. */
@Composable
fun RemovedRow(l: Lesson, onRestore: () -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.padding(start = 24.dp, end = 16.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Outlined.EventBusy, null, Modifier.size(15.dp), tint = muted)
        Spacer(Modifier.width(8.dp))
        Text(
            "Vyškrtnuté: ${l.title} · ${l.start.format(HM)}", Modifier.weight(1f),
            fontSize = 12.5.sp, lineHeight = 17.sp, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = onRestore) { Text("Vrátiť", fontSize = 13.sp, color = MaterialTheme.colorScheme.primary) }
    }
}

@Composable
private fun SheetHead(date: LocalDate, title: String, sub: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        DateTile(date, highlighted = true)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 20.sp, lineHeight = 25.sp, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(sub, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun NoteField(label: String, placeholder: String, text: String, onText: (String) -> Unit) {
    OutlinedTextField(
        text, onText, label = { Text(label) }, placeholder = { Text(placeholder) },
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        minLines = 2, maxLines = 6,
        shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().heightIn(min = 88.dp),
    )
}

/** Saves the note; emptying a saved one deletes it. */
@Composable
private fun SaveButton(text: String, saved: String?, onSave: () -> Unit) {
    GradientButton(
        onClick = onSave, enabled = text.trim() != saved.orEmpty(), modifier = Modifier.fillMaxWidth().height(52.dp),
    ) {
        Text(if (text.isBlank() && saved != null) "Zmazať" else "Uložiť", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}

@Composable
private fun ActionRow(icon: ImageVector, color: Color, title: String, sub: String, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick).padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(RoundedCornerShape(13.dp)).background(color.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(20.dp), tint = color) }
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Text(sub, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
