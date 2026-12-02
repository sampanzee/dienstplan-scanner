package de.sampanzee.dienstplanscanner

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.TimeZone
import kotlin.math.abs

enum class Status { SURE, UNSURE, UNKNOWN, MANUAL }

/** Ein Tag in der Kontrollansicht. */
data class DayEntry(
    val cell: CellResult,
    val dienstId: String?,
    val status: Status,
    val similarity: Int,   // 0..100
    val extra: String,     // z. B. "ST58"
    val wish: Boolean,     // Wunschdienst
    val skip: Boolean = false
)

object Classifier {

    fun dist(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += abs(a[i] - b[i])
        return s / 8f
    }

    private fun tok(t: String): Pair<String, String> {
        val p = t.split(":")
        val h = p[0].toInt()
        val m = p.getOrElse(1) { "00" }
        return Pair("$h$m", "$h")
    }

    /** Passen die gelesenen Ziffern zu den Zeiten des Dienstes? */
    fun digitScore(d: Dienst, digits: String): Int {
        if (d.allDay || digits.isEmpty()) return 0
        var s = 0
        try {
            val (sFull, sHour) = tok(d.start)
            val (eFull, eHour) = tok(d.end)
            if (digits.contains(sFull)) s += 2 else if (sHour.length == 2 && digits.contains(sHour)) s += 1
            if (digits.contains(eFull)) s += 2 else if (eHour.length == 2 && digits.contains(eHour)) s += 1
        } catch (e: Exception) {
            return 0
        }
        return s
    }

    fun classify(cell: CellResult, dienste: List<Dienst>): Triple<Dienst?, Status, Int> {
        val scored = dienste.filter { it.samples.isNotEmpty() }
            .map { d -> Pair(d, d.samples.minOf { dist(it, cell.features) }) }
            .sortedBy { it.second }
        if (scored.isEmpty()) return Triple(null, Status.UNKNOWN, 0)
        val best = scored[0]
        val sim = ((1f - best.second) * 100f).toInt().coerceIn(0, 100)
        if (best.second > 0.45f) return Triple(null, Status.UNKNOWN, sim)
        val near = scored.filter { it.second <= best.second + 0.08f }
        var chosen = best
        var ambiguous = false
        if (near.size > 1) {
            val withScore = near.map { Pair(it, digitScore(it.first, cell.digits)) }
            val maxS = withScore.maxOf { it.second }
            val top = withScore.filter { it.second == maxS }
            if (maxS > 0 && top.size == 1) {
                chosen = top[0].first
            } else {
                ambiguous = true
                chosen = top.minByOrNull { it.first.second }!!.first
            }
        }
        val status = if (!ambiguous && chosen.second < 0.25f) Status.SURE else Status.UNSURE
        return Triple(chosen.first, status, sim)
    }

    fun buildEntries(cells: List<CellResult>, dienste: List<Dienst>): List<DayEntry> = cells.map { c ->
        val (d, st, sim) = classify(c, dienste)
        val up = c.noteText.uppercase()
        val station = Regex("S[T7]\\s*(\\d{2,3})").find(up)?.let { "ST" + it.groupValues[1] } ?: ""
        val wish = Regex("\\bW\\s?U\\b").containsMatchIn(up)
        DayEntry(c, d?.id, st, sim, station, wish)
    }

    /** Nach manueller Zuordnung: sehr aehnliche, noch offene Tage gleich mit zuordnen. */
    fun propagate(entries: List<DayEntry>, index: Int, dienst: Dienst): Pair<List<DayEntry>, Int> {
        val src = entries[index]
        val srcScore = digitScore(dienst, src.cell.digits)
        var count = 0
        val out = entries.mapIndexed { i, e ->
            if (i == index || e.status == Status.SURE || e.status == Status.MANUAL) return@mapIndexed e
            if (dist(e.cell.features, src.cell.features) > 0.2f) return@mapIndexed e
            if (digitScore(dienst, e.cell.digits) < srcScore) return@mapIndexed e
            count++
            e.copy(dienstId = dienst.id, status = Status.UNSURE, skip = false)
        }
        return Pair(out, count)
    }
}

object CalendarHelper {

    data class Cal(val id: Long, val name: String, val account: String, val primary: Boolean)

    fun list(context: Context): List<Cal> {
        val out = mutableListOf<Cal>()
        val proj = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.ACCOUNT_TYPE,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.OWNER_ACCOUNT
        )
        context.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, proj, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val access = c.getInt(4)
                if (access < CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) continue
                val account = c.getString(2) ?: ""
                val type = c.getString(3) ?: ""
                val owner = c.getString(5) ?: ""
                out += Cal(
                    id = c.getLong(0),
                    name = c.getString(1) ?: "Kalender",
                    account = account,
                    primary = type == "com.google" && owner == account
                )
            }
        }
        return out.sortedWith(compareByDescending<Cal> { it.primary }.thenBy { it.account }.thenBy { it.name })
    }

    fun delete(context: Context, eventId: Long) {
        try {
            context.contentResolver.delete(ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, eventId), null, null)
        } catch (e: Exception) {
            // Termin gibt es nicht mehr – egal
        }
    }

    fun insert(context: Context, calId: Long, date: LocalDate, d: Dienst, title: String, description: String): Long? {
        val v = ContentValues()
        v.put(CalendarContract.Events.CALENDAR_ID, calId)
        v.put(CalendarContract.Events.TITLE, title)
        v.put(CalendarContract.Events.DESCRIPTION, description)
        if (d.allDay) {
            v.put(CalendarContract.Events.ALL_DAY, 1)
            v.put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
            v.put(CalendarContract.Events.DTSTART, date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            v.put(CalendarContract.Events.DTEND, date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            v.put(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_FREE)
        } else {
            val zone = ZoneId.systemDefault()
            val st = LocalTime.parse(d.start)
            val en = LocalTime.parse(d.end)
            val endDate = if (!en.isAfter(st)) date.plusDays(1) else date
            v.put(CalendarContract.Events.ALL_DAY, 0)
            v.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            v.put(CalendarContract.Events.DTSTART, ZonedDateTime.of(date, st, zone).toInstant().toEpochMilli())
            v.put(CalendarContract.Events.DTEND, ZonedDateTime.of(endDate, en, zone).toInstant().toEpochMilli())
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) ?: return null
        return ContentUris.parseId(uri)
    }
}
