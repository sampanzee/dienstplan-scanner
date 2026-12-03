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
    /** Gelernte Merkmale (Farbverteilung) der Symbole dieses Dienstes. */
    val samples: List<FloatArray> = emptyList(),
    /** Gelernte Muster der Uhrzeiten im Symbol. */
    val timeSamples: List<FloatArray> = emptyList(),
    /** Kleines Vorschaubild des Symbols (PNG, Base64). */
    val thumb: String? = null
) {
    fun timeText(): String = if (allDay) "ganztägig" else "$start – $end" + if (end <= start) " (+1 Tag)" else ""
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
    fun eventIds(): MutableMap<String, Long> {
        val o = JSONObject(prefs.getString("events", "{}") ?: "{}")
        val map = mutableMapOf<String, Long>()
        for (k in o.keys()) map[k] = o.getLong(k)
        return map
    }

    fun saveEventIds(map: Map<String, Long>) {
        val o = JSONObject()
        for ((k, v) in map) o.put(k, v)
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
