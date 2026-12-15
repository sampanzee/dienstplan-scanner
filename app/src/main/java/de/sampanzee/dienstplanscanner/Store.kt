package de.sampanzee.dienstplanscanner

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.UUID

/** Ein Dienst (Symbol im Plan) mit Namen und Zeiten. */
data class Dienst(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val allDay: Boolean,
    val start: String = "08:00",
    val end: String = "16:00",
    val enabled: Boolean = true,
    /** Ende erst am Folgetag (wird automatisch angenommen, wenn das Ende nicht nach dem Beginn liegt). */
    val endNextDay: Boolean = false,
    /** Geteilter Dienst: zweiter Teil, z. B. Bereitschaft am Nachmittag bis zum naechsten Morgen. */
    val part2: Boolean = false,
    val name2: String = "Bereitschaft",
    val start2: String = "16:00",
    val end2: String = "08:00",
    val end2NextDay: Boolean = false,
    /** Gelernte Merkmale (Farbverteilung) der Symbole dieses Dienstes. */
    val samples: List<FloatArray> = emptyList(),
    /** Gelernte Muster der Uhrzeiten im Symbol. */
    val timeSamples: List<FloatArray> = emptyList(),
    /** Kleines Vorschaubild des Symbols (PNG, Base64). */
    val thumb: String? = null
) {
    /** Ein Zeitabschnitt, der als eigener Kalendertermin eingetragen wird. */
    data class Part(val title: String, val start: String, val end: String, val nextDay: Boolean)

    fun parts(): List<Part> {
        if (allDay) return emptyList()
        val list = mutableListOf(Part(name, start, end, endNextDay || end <= start))
        if (part2) list += Part(name2.ifBlank { "$name Teil 2" }, start2, end2, end2NextDay || end2 <= start2)
        return list
    }

    fun timeText(): String {
        if (allDay) return "ganztägig"
        return parts().mapIndexed { i, p ->
            (if (i > 0) "${p.title} " else "") + "${p.start} – ${p.end}" + if (p.nextDay) " (+1 Tag)" else ""
        }.joinToString(", ")
    }
}

object Store {
    private lateinit var prefs: SharedPreferences
    private const val MAX_SAMPLES = 12
    private const val MAX_TIME_SAMPLES = 8

    fun init(context: Context) {
        prefs = context.getSharedPreferences("daten", Context.MODE_PRIVATE)
    }

    var name: String
        get() = prefs.getString("name", "") ?: ""
        set(value) = prefs.edit().putString("name", value).apply()

    var calendarId: Long
        get() = prefs.getLong("calendarId", -1L)
        set(value) = prefs.edit().putLong("calendarId", value).apply()

    var calendarName: String
        get() = prefs.getString("calendarName", "") ?: ""
        set(value) = prefs.edit().putString("calendarName", value).apply()

    fun defaultDienste(): List<Dienst> = listOf(
        Dienst(name = "Z-Dienst", allDay = false, start = "09:00", end = "15:30"),
        Dienst(name = "Z-Dienst 10 Uhr", allDay = false, start = "10:00", end = "16:30"),
        Dienst(name = "Z-Dienst + Bereitschaft", allDay = false, start = "10:00", end = "08:00"),
        Dienst(name = "F-Dienst", allDay = false, start = "08:00", end = "14:00"),
        Dienst(name = "F-Dienst bis 14:30", allDay = false, start = "08:00", end = "14:30"),
        Dienst(name = "F-Dienst bis 16 Uhr", allDay = false, start = "08:00", end = "16:00"),
        Dienst(name = "Urlaub", allDay = true),
        Dienst(name = "Frei", allDay = true),
        Dienst(name = "Feiertag frei", allDay = true)
    )

    fun loadDienste(): List<Dienst> {
        val raw = prefs.getString("dienste", null) ?: return defaultDienste().also { saveDienste(it) }
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val sArr = o.optJSONArray("samples") ?: JSONArray()
                val samples = (0 until sArr.length()).map { j ->
                    val f = sArr.getJSONArray(j)
                    FloatArray(f.length()) { k -> f.getDouble(k).toFloat() }
                }
                val tArr = o.optJSONArray("timeSamples") ?: JSONArray()
                val timeSamples = (0 until tArr.length()).map { j ->
                    val f = tArr.getJSONArray(j)
                    FloatArray(f.length()) { k -> f.getDouble(k).toFloat() }
                }
                Dienst(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    allDay = o.getBoolean("allDay"),
                    start = o.optString("start", "08:00"),
                    end = o.optString("end", "16:00"),
                    enabled = o.optBoolean("enabled", true),
                    endNextDay = o.optBoolean("endNextDay", false),
                    part2 = o.optBoolean("part2", false),
                    name2 = o.optString("name2", "Bereitschaft"),
                    start2 = o.optString("start2", "16:00"),
                    end2 = o.optString("end2", "08:00"),
                    end2NextDay = o.optBoolean("end2NextDay", false),
                    samples = samples,
                    timeSamples = timeSamples,
                    thumb = if (o.has("thumb")) o.getString("thumb") else null
                )
            }
        } catch (e: Exception) {
            defaultDienste()
        }
    }

    fun saveDienste(list: List<Dienst>) {
        val arr = JSONArray()
        for (d in list) {
            val o = JSONObject()
            o.put("id", d.id)
            o.put("name", d.name)
            o.put("allDay", d.allDay)
            o.put("start", d.start)
            o.put("end", d.end)
            o.put("enabled", d.enabled)
            o.put("endNextDay", d.endNextDay)
            o.put("part2", d.part2)
            o.put("name2", d.name2)
            o.put("start2", d.start2)
            o.put("end2", d.end2)
            o.put("end2NextDay", d.end2NextDay)
            val sArr = JSONArray()
            for (s in d.samples) {
                val f = JSONArray()
                for (v in s) f.put(Math.round(v * 1000.0) / 1000.0)
                sArr.put(f)
            }
            o.put("samples", sArr)
            val tArr = JSONArray()
            for (t in d.timeSamples) {
                val f = JSONArray()
                for (v in t) f.put(Math.round(v * 100.0) / 100.0)
                tArr.put(f)
            }
            o.put("timeSamples", tArr)
            if (d.thumb != null) o.put("thumb", d.thumb)
            arr.put(o)
        }
        prefs.edit().putString("dienste", arr.toString()).apply()
    }

    fun addSample(d: Dienst, features: FloatArray, timeVec: FloatArray, icon: Bitmap): Dienst {
        val list = (d.samples + listOf(features)).takeLast(MAX_SAMPLES)
        val times = if (d.allDay) d.timeSamples else (d.timeSamples + listOf(timeVec)).takeLast(MAX_TIME_SAMPLES)
        return d.copy(samples = list, timeSamples = times, thumb = encodeThumb(icon))
    }

    /** Termin-IDs, die diese App angelegt hat (Datum -> Termin-ID). */
    fun eventIds(): MutableMap<String, MutableList<Long>> {
        val o = JSONObject(prefs.getString("events", "{}") ?: "{}")
        val map = mutableMapOf<String, MutableList<Long>>()
        for (k in o.keys()) {
            val arr = o.optJSONArray(k)
            map[k] = if (arr != null) MutableList(arr.length()) { arr.getLong(it) } else mutableListOf(o.getLong(k))
        }
        return map
    }

    fun saveEventIds(map: Map<String, List<Long>>) {
        val o = JSONObject()
        for ((k, v) in map) if (v.isNotEmpty()) o.put(k, JSONArray(v))
        prefs.edit().putString("events", o.toString()).apply()
    }

    private fun encodeThumb(bmp: Bitmap): String {
        val h = 64
        val w = (bmp.width * h / bmp.height.coerceAtLeast(1)).coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(bmp, w, h, true)
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.PNG, 100, out)
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    fun decodeThumb(s: String?): Bitmap? {
        if (s == null) return null
        return try {
            val b = Base64.decode(s, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(b, 0, b.size)
        } catch (e: Exception) {
            null
        }
    }
}
