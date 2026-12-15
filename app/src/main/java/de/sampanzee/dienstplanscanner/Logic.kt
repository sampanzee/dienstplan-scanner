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
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class Status { SURE, UNSURE, UNKNOWN, MANUAL }

/** Ein Tag in der Kontrollansicht. */
data class DayEntry(
    val cell: CellResult,
    val dienstId: String?,
    val status: Status,
    val similarity: Int,   // 0..100
    val extra: String,     // z. B. "ST58"
    val wish: Boolean,     // Wunschdienst
    val skip: Boolean = false,
    val reason: String = ""
)

object Classifier {

    data class Result(val dienst: Dienst?, val status: Status, val similarity: Int, val reason: String)

    fun dist(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += abs(a[i] - b[i])
        return s / 8f
    }

    private fun lev(a: String, b: String): Int {
        val d = Array(a.length + 1) { IntArray(b.length + 1) }
        for (i in 0..a.length) d[i][0] = i
        for (j in 0..b.length) d[0][j] = j
        for (i in 1..a.length) for (j in 1..b.length) {
            val c = if (a[i - 1] == b[j - 1]) 0 else 1
            d[i][j] = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + c)
        }
        return d[a.length][b.length]
    }

    private fun tok(t: String): String {
        val p = t.split(":")
        return "${p[0].toInt()}${p.getOrElse(1) { "00" }}"
    }

    /** Ziffern, die im Symbol stehen muessten, z. B. 08:00-14:30 -> "8001430". */
    fun expectedDigits(d: Dienst): String? {
        if (d.allDay) return null
        return try {
            tok(d.start) + tok(d.end)
        } catch (e: Exception) {
            null
        }
    }

    /** 0 = gelesene Ziffern passen genau zu den Zeiten des Dienstes; null = nichts Brauchbares gelesen. */
    fun digitDistance(d: Dienst, digits: String): Int? {
        val e = expectedDigits(d) ?: return null
        if (digits.length < 4) return null
        return lev(digits, e)
    }

    /** Aehnlichkeit zweier Uhrzeit-Muster (-1..1), kleine Verschiebungen erlaubt. */
    fun ncc(a: FloatArray, b: FloatArray): Float {
        val w = Scanner.TIME_W
        val h = Scanner.TIME_H
        if (a.size != w * h || b.size != w * h) return -1f
        var best = -1f
        for (dy in -2..2) for (dx in -2..2) {
            val ya = max(0, dy)
            val yb = h + min(0, dy)
            val xa = max(0, dx)
            val xb = w + min(0, dx)
            var sa = 0f
            var sb = 0f
            var n = 0
            for (y in ya until yb) for (x in xa until xb) {
                sa += a[y * w + x]; sb += b[(y - dy) * w + (x - dx)]; n++
            }
            if (n == 0) continue
            val ma = sa / n
            val mb = sb / n
            var num = 0f
            var da = 0f
            var db = 0f
            for (y in ya until yb) for (x in xa until xb) {
                val va = a[y * w + x] - ma
                val vb = b[(y - dy) * w + (x - dx)] - mb
                num += va * vb; da += va * va; db += vb * vb
            }
            val v = num / sqrt(da * db + 1e-6f)
            if (v > best) best = v
        }
        return best
    }

    private fun timeSim(d: Dienst, vec: FloatArray): Float? =
        if (d.timeSamples.isEmpty()) null else d.timeSamples.maxOf { ncc(it, vec) }

    fun classify(cell: CellResult, dienste: List<Dienst>): Result {
        val scored = dienste.filter { it.samples.isNotEmpty() }
            .map { d -> Pair(d, d.samples.minOf { dist(it, cell.features) }) }
            .sortedBy { it.second }
        val best = scored.firstOrNull()
        val sim = best?.let { ((1f - it.second) * 100f).toInt().coerceIn(0, 100) } ?: 0
        val digits = cell.digits

        // Symbol noch unbekannt: nur ueber die gelesene Uhrzeit
        if (best == null || best.second > 0.45f) {
            val dd = dienste.mapNotNull { d -> digitDistance(d, digits)?.let { Pair(d, it) } }
            if (dd.isNotEmpty()) {
                val minD = dd.minOf { it.second }
                val top = dd.filter { it.second == minD }
                if (minD == 0 && top.size == 1) return Result(top[0].first, Status.UNSURE, sim, "nur nach Uhrzeit")
            }
            return Result(null, Status.UNKNOWN, sim, "")
        }

        // Ganztaegig (Urlaub, frei …): Farbe entscheidet
        if (best.first.allDay) {
            return Result(best.first, if (best.second < 0.25f) Status.SURE else Status.UNSURE, sim, "")
        }

        // Dienst mit Uhrzeit: in Frage kommen farblich aehnliche Dienste
        // und alle Dienste mit Uhrzeit, die noch kein Bild gelernt haben
        val family = (scored.filter { !it.first.allDay && it.second <= best.second + 0.08f }.map { it.first } +
            dienste.filter { !it.allDay && it.samples.isEmpty() }).distinctBy { it.id }
        if (family.size == 1) {
            return Result(best.first, if (best.second < 0.25f) Status.SURE else Status.UNSURE, sim, "")
        }

        // 1. Gelesene Uhrzeit
        val dd = family.mapNotNull { d -> digitDistance(d, digits)?.let { Pair(d, it) } }
        if (dd.isNotEmpty()) {
            val minD = dd.minOf { it.second }
            val top = dd.filter { it.second == minD }
            if (minD <= 1 && top.size == 1) {
                val st = if (minD == 0 && best.second < 0.3f) Status.SURE else Status.UNSURE
                return Result(top[0].first, st, sim, "")
            }
        }

        // 2. Gelerntes Uhrzeit-Muster (nur wenn alle Varianten schon gelernt sind)
        val ts = family.map { d -> Pair(d, timeSim(d, cell.timeVec)) }
        if (ts.all { it.second != null }) {
            val sorted = ts.sortedByDescending { it.second!! }
            val b0 = sorted[0]
            val margin = if (sorted.size > 1) b0.second!! - sorted[1].second!! else 1f
            if (b0.second!! >= 0.6f && margin >= 0.08f) {
                val st = if (b0.second!! >= 0.75f && margin >= 0.15f && best.second < 0.25f) Status.SURE else Status.UNSURE
                return Result(b0.first, st, sim, "")
            }
        }

        // 3. Nur nach Farbe – Uhrzeit unklar
        return Result(best.first, Status.UNSURE, sim, "Uhrzeit nicht sicher lesbar")
    }

    fun buildEntries(cells: List<CellResult>, dienste: List<Dienst>): List<DayEntry> = cells.map { c ->
        val r = classify(c, dienste)
        val up = c.noteText.uppercase()
        val station = Regex("S[T7]\\s*(\\d{2,3})").find(up)?.let { "ST" + it.groupValues[1] } ?: ""
        val wish = Regex("\\bW\\s?U\\b").containsMatchIn(up)
        DayEntry(c, r.dienst?.id, r.status, r.similarity, station, wish, reason = r.reason)
    }

    /** Dienste plus das, was der Nutzer in dieser Kontrollansicht schon zugeordnet hat. */
    fun withManual(dienste: List<Dienst>, entries: List<DayEntry>): List<Dienst> = dienste.map { d ->
        val ms = entries.filter { it.status == Status.MANUAL && !it.skip && it.dienstId == d.id }
        if (ms.isEmpty()) d else d.copy(
            samples = d.samples + ms.map { it.cell.features },
            timeSamples = if (d.allDay) d.timeSamples else d.timeSamples + ms.map { it.cell.timeVec }
        )
    }

    /** Alle nicht von Hand festgelegten Tage neu bewerten. Liefert die Liste und die Zahl geaenderter Tage. */
    fun reclassify(entries: List<DayEntry>, dienste: List<Dienst>): Pair<List<DayEntry>, Int> {
        val work = withManual(dienste, entries)
        var changed = 0
        val out = entries.map { e ->
            if (e.status == Status.MANUAL || e.skip) return@map e
            val r = classify(e.cell, work)
            if (r.dienst?.id != e.dienstId) changed++
            e.copy(dienstId = r.dienst?.id, status = r.status, similarity = r.similarity, reason = r.reason)
        }
        return Pair(out, changed)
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

    fun insert(
        context: Context, calId: Long, date: LocalDate, allDay: Boolean,
        start: String, end: String, nextDay: Boolean, title: String, description: String
    ): Long? {
        val v = ContentValues()
        v.put(CalendarContract.Events.CALENDAR_ID, calId)
        v.put(CalendarContract.Events.TITLE, title)
        v.put(CalendarContract.Events.DESCRIPTION, description)
        if (allDay) {
            v.put(CalendarContract.Events.ALL_DAY, 1)
            v.put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
            v.put(CalendarContract.Events.DTSTART, date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            v.put(CalendarContract.Events.DTEND, date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            v.put(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_FREE)
        } else {
            val zone = ZoneId.systemDefault()
            val st = LocalTime.parse(start)
            val en = LocalTime.parse(end)
            val endDate = if (nextDay || !en.isAfter(st)) date.plusDays(1) else date
            v.put(CalendarContract.Events.ALL_DAY, 0)
            v.put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            v.put(CalendarContract.Events.DTSTART, ZonedDateTime.of(date, st, zone).toInstant().toEpochMilli())
            v.put(CalendarContract.Events.DTEND, ZonedDateTime.of(endDate, en, zone).toInstant().toEpochMilli())
        }
        val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v) ?: return null
        return ContentUris.parseId(uri)
    }
}
