package de.sampanzee.dienstplanscanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.time.YearMonth
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Ergebnis fuer einen Tag. Enthaelt nur Daten aus der eigenen Zeile. */
class CellResult(
    val day: Int,
    val icon: Bitmap,
    val note: Bitmap,
    val features: FloatArray,
    /** Text, der im aufbereiteten Uhrzeit-Bereich gelesen wurde. */
    val iconText: String,
    val noteText: String,
    /** Aufbereitetes Bild der Uhrzeiten (schwarz auf weiss). */
    val timeImg: Bitmap?,
    /** Verkleinertes Muster der Uhrzeiten (24 x 20) zum Wiedererkennen. */
    val timeVec: FloatArray
) {
    /** Ziffern im Symbol, z. B. "8001400" fuer F 8:00 - 14:00. */
    val digits: String = iconText
        .replace('o', '0').replace('O', '0')
        .replace('l', '1').replace('I', '1').replace('|', '1')
        .filter { it.isDigit() }
}

class ScanResult(val year: Int?, val month: Int?, val cells: List<CellResult>)

class ScanException(message: String) : Exception(message)

private class Num(val v: Int, val cx: Float, val cy: Float, val h: Float)

private class Header(
    val x1: Float,       // x-Mitte von Tag 1
    val sp: Float,       // Abstand zwischen zwei Tagen
    val yMean: Float,
    val xMean: Float,
    val slope: Float,    // Neigung der Kopfzeile (dy/dx)
    val maxDay: Int,
    val h: Float         // Schrifthoehe der Tageszahlen
) {
    fun yAt(x: Float) = yMean + slope * (x - xMean)
}

object Scanner {

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private val monthNames = listOf(
        "januar" to 1, "februar" to 2, "märz" to 3, "maerz" to 3, "marz" to 3, "april" to 4,
        "mai" to 5, "juni" to 6, "juli" to 7, "august" to 8, "september" to 9,
        "oktober" to 10, "november" to 11, "dezember" to 12
    )

    suspend fun scan(context: Context, uri: Uri, name: String): ScanResult = withContext(Dispatchers.Default) {
        var bmp = loadBitmap(context, uri)
        try {
            // 1. Texterkennung, notfalls in gedrehten Lagen
            var text: Text? = null
            var header: Header? = null
            for (rot in listOf(0f, 90f, 270f, 180f)) {
                val b = if (rot == 0f) bmp else rotate(bmp, rot)
                val t = ocr(b)
                val h = findHeader(t)
                if (h != null) {
                    if (b !== bmp) {
                        bmp.recycle(); bmp = b
                    }
                    text = t; header = h
                    break
                } else if (b !== bmp) {
                    b.recycle()
                }
            }
            if (text == null || header == null) {
                throw ScanException(
                    "Die Tageszahlen (01, 02, 03 …) im Kopf des Plans wurden nicht gefunden. " +
                        "Bitte den Plan gerade, scharf und in voller Breite fotografieren."
                )
            }

            // 2. Schiefes Foto gerade drehen
            val angle = Math.toDegrees(atan(header.slope.toDouble())).toFloat()
            if (abs(angle) > 0.3f) {
                val b = rotate(bmp, -angle)
                bmp.recycle(); bmp = b
                text = ocr(bmp)
                header = findHeader(text) ?: throw ScanException(
                    "Die Tageszahlen konnten nach dem Geraderichten nicht mehr gelesen werden. Bitte das Foto gerader aufnehmen."
                )
            }

            // 3. Monat und Jahr
            val (year, month) = findMonth(text.text)

            // 4. Zeile mit dem Namen suchen; alle anderen Namen werden ignoriert
            val nameBox = findName(text, name, header)

            val n = if (year != null && month != null) YearMonth.of(year, month).lengthOfMonth()
            else max(28, header.maxDay)

            // 5. Nur diese eine Zeile auswerten
            val cells = readRow(bmp, header, nameBox, n)
            ScanResult(year, month, cells)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    // ---------------------------------------------------------------- Bild laden

    private fun loadBitmap(context: Context, uri: Uri): Bitmap {
        val cr = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) throw ScanException("Das Bild konnte nicht geöffnet werden.")
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > 6200) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bmp = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
            ?: throw ScanException("Das Bild konnte nicht geöffnet werden.")
        val orientation = try {
            cr.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }
        val deg = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (deg != 0f) {
            val r = rotate(bmp, deg)
            bmp.recycle(); bmp = r
        }
        val longSide = max(bmp.width, bmp.height)
        if (longSide > 5000) {
            val f = 5000f / longSide
            val s = Bitmap.createScaledBitmap(bmp, (bmp.width * f).roundToInt(), (bmp.height * f).roundToInt(), true)
            if (s !== bmp) bmp.recycle()
            bmp = s
        }
        return bmp
    }

    /** Dreht das Bild; neue Ecken werden weiss gefuellt. */
    private fun rotate(src: Bitmap, deg: Float): Bitmap {
        val m = Matrix().apply { postRotate(deg) }
        val r = RectF(0f, 0f, src.width.toFloat(), src.height.toFloat())
        m.mapRect(r)
        m.postTranslate(-r.left, -r.top)
        val out = Bitmap.createBitmap(r.width().roundToInt().coerceAtLeast(1), r.height().roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.drawColor(Color.WHITE)
        c.drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private suspend fun ocr(bmp: Bitmap): Text = recognizer.process(InputImage.fromBitmap(bmp, 0)).await()

    // ---------------------------------------------------------------- Kopfzeile

    private fun findHeader(text: Text): Header? {
        val nums = mutableListOf<Num>()
        val twoDigits = Regex("\\d{1,2}")
        val fourDigits = Regex("\\d{4}")
        for (block in text.textBlocks) for (line in block.lines) for (el in line.elements) {
            val box = el.boundingBox ?: continue
            val t = el.text.trim().trimEnd('.', ',')
            if (twoDigits.matches(t)) {
                val v = t.toInt()
                if (v in 1..31) nums += Num(v, box.exactCenterX(), box.exactCenterY(), box.height().toFloat())
            } else if (fourDigits.matches(t)) {
                val a = t.substring(0, 2).toInt()
                val b = t.substring(2, 4).toInt()
                if (a in 1..30 && b == a + 1) {
                    val half = box.width() / 4f
                    nums += Num(a, box.exactCenterX() - half, box.exactCenterY(), box.height().toFloat())
                    nums += Num(b, box.exactCenterX() + half, box.exactCenterY(), box.height().toFloat())
                }
            }
        }
        if (nums.size < 8) return null
        nums.sortBy { it.cx }
        val n = nums.size
        val len = IntArray(n) { 1 }
        val prev = IntArray(n) { -1 }
        for (i in 0 until n) {
            for (j in 0 until i) {
                val a = nums[j]
                val b = nums[i]
                if (b.v <= a.v) continue
                val dx = b.cx - a.cx
                if (dx < 0.5f * a.h * (b.v - a.v)) continue
                if (dx > 6f * max(a.h, b.h) * (b.v - a.v)) continue
                val tol = max(a.h, b.h) * 0.8f + dx * 0.09f
                if (abs(b.cy - a.cy) > tol) continue
                if (len[j] + 1 > len[i]) {
                    len[i] = len[j] + 1
                    prev[i] = j
                }
            }
        }
        var best = 0
        for (i in 0 until n) if (len[i] > len[best]) best = i
        if (len[best] < 8) return null
        var chain = mutableListOf<Num>()
        var k = best
        while (k >= 0) {
            chain.add(nums[k]); k = prev[k]
        }
        chain.reverse()

        // x = a + b * Tag, Ausreisser entfernen
        var fit = fitLine(chain.map { it.v.toFloat() }, chain.map { it.cx })
        val filtered = chain.filter { abs(it.cx - (fit.first + fit.second * it.v)) < 0.35f * fit.second }
        if (filtered.size >= 8) {
            chain = filtered.toMutableList()
            fit = fitLine(chain.map { it.v.toFloat() }, chain.map { it.cx })
        }
        val sp = fit.second
        if (sp <= 0f) return null
        val yFit = fitLine(chain.map { it.cx }, chain.map { it.cy })
        val xMean = chain.map { it.cx }.average().toFloat()
        val yMean = chain.map { it.cy }.average().toFloat()
        val hMed = chain.map { it.h }.sorted()[chain.size / 2]
        return Header(
            x1 = fit.first + sp,
            sp = sp,
            yMean = yMean,
            xMean = xMean,
            slope = yFit.second,
            maxDay = chain.maxOf { it.v },
            h = hMed
        )
    }

    /** Lineare Regression y = a + b*x. */
    private fun fitLine(xs: List<Float>, ys: List<Float>): Pair<Float, Float> {
        val n = xs.size
        val mx = xs.average()
        val my = ys.average()
        var sxx = 0.0
        var sxy = 0.0
        for (i in 0 until n) {
            sxx += (xs[i] - mx) * (xs[i] - mx)
            sxy += (xs[i] - mx) * (ys[i] - my)
        }
        val b = if (sxx > 0) sxy / sxx else 0.0
        val a = my - b * mx
        return Pair(a.toFloat(), b.toFloat())
    }

    private fun findMonth(all: String): Pair<Int?, Int?> {
        val m = Regex(
            "(Januar|Februar|März|Maerz|Marz|April|Mai|Juni|Juli|August|September|Oktober|November|Dezember)\\s*(20\\d\\d)",
            RegexOption.IGNORE_CASE
        ).find(all) ?: return Pair(null, null)
        val month = monthNames.firstOrNull { it.first == m.groupValues[1].lowercase() }?.second
        return Pair(m.groupValues[2].toInt(), month)
    }

    // ---------------------------------------------------------------- Name

    fun normalize(s: String): String {
        val t = s.lowercase()
            .replace("ä", "ae").replace("ö", "oe").replace("ü", "ue").replace("ß", "ss")
        return t.map { if (it in 'a'..'z' || it in '0'..'9') it else ' ' }.joinToString("")
            .trim().replace(Regex("\\s+"), " ")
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

    private fun tolerance(t: String) = when {
        t.length <= 3 -> 0
        t.length <= 6 -> 1
        else -> 2
    }

    private fun findName(text: Text, name: String, header: Header): RectF {
        val tokens = normalize(name).split(" ").filter { it.length >= 2 }
        if (tokens.isEmpty()) throw ScanException("Bitte zuerst in den Einstellungen deinen Namen eintragen.")
        val matches = mutableListOf<RectF>()
        for (block in text.textBlocks) for (line in block.lines) {
            // nur Woerter links von Tag 1 und unterhalb der Kopfzeile
            val words = line.elements.mapNotNull { el ->
                val b = el.boundingBox ?: return@mapNotNull null
                if (b.exactCenterX() > header.x1 - header.sp * 0.3f) return@mapNotNull null
                if (b.exactCenterY() < header.yAt(b.exactCenterX()) + header.h) return@mapNotNull null
                Pair(normalize(el.text), b)
            }.filter { it.first.isNotEmpty() }
            if (words.isEmpty()) continue
            val used = mutableListOf<Rect>()
            var all = true
            for (t in tokens) {
                val hit = words.firstOrNull { w -> w.first.split(" ").any { lev(t, it) <= tolerance(t) } }
                if (hit == null) {
                    all = false; break
                }
                used += hit.second
            }
            if (all) {
                val r = RectF(used[0])
                for (u in used) r.union(RectF(u))
                matches += r
            }
        }
        if (matches.isEmpty()) {
            throw ScanException(
                "Der Name „$name“ wurde im Plan nicht gefunden. Bitte prüfen, ob er in den Einstellungen genau so " +
                    "geschrieben ist wie im Plan (der Nachname reicht), und das Foto scharf aufnehmen."
            )
        }
        // Gleiche Zeile kann doppelt erkannt werden -> nach Hoehe zusammenfassen
        val distinct = mutableListOf<RectF>()
        for (m in matches) if (distinct.none { abs(it.centerY() - m.centerY()) < header.sp * 0.5f }) distinct += m
        if (distinct.size > 1) {
            throw ScanException("Der Name „$name“ passt auf mehrere Zeilen. Bitte in den Einstellungen genauer eintragen (z. B. mit Vornamen).")
        }
        return distinct[0]
    }

    // ---------------------------------------------------------------- Zeile auslesen

    private suspend fun readRow(bmp: Bitmap, header: Header, nameBox: RectF, n: Int): List<CellResult> {
        val sp = header.sp
        val xL = header.x1 - sp / 2f
        val xR = header.x1 + (n - 1) * sp + sp / 2f
        val nameCy = nameBox.centerY()

        val rx0 = max(0, (xL - 2.5f * sp).toInt())
        val rx1 = min(bmp.width, (xR + 2f * sp).toInt())
        val ry0 = max(0, (nameCy - 1.6f * sp).toInt())
        val ry1 = min(bmp.height, (nameCy + 1.6f * sp).toInt())
        val rw = rx1 - rx0
        val rh = ry1 - ry0
        if (rw < sp * 5 || rh < sp) throw ScanException("Die Zeile liegt zu nah am Bildrand. Bitte den ganzen Plan fotografieren.")
        val px = IntArray(rw * rh)
        bmp.getPixels(px, 0, rw, rx0, ry0, rw, rh)

        // Weissabgleich (helles Papier = weiss)
        val wb = whiteBalance(px)
        val rr = IntArray(px.size)
        val gg = IntArray(px.size)
        val bb = IntArray(px.size)
        val ink = FloatArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            val r = min(255, (Color.red(c) * 255f / wb[0]).toInt())
            val g = min(255, (Color.green(c) * 255f / wb[1]).toInt())
            val b = min(255, (Color.blue(c) * 255f / wb[2]).toInt())
            rr[i] = r; gg[i] = g; bb[i] = b
            val mx = max(r, max(g, b))
            val mn = min(r, min(g, b))
            ink[i] = 0.5f * (1f - mn / 255f) + 0.5f * ((mx - mn) / 255f)
        }

        // Senkrechte Mitte der Symbole suchen
        val cx0 = (xL - rx0).toInt().coerceIn(0, rw - 1)
        val cx1 = (xR - rx0).toInt().coerceIn(cx0 + 1, rw)
        val rowInk = FloatArray(rh)
        for (y in 0 until rh) {
            var s = 0f
            var c = 0
            var x = cx0
            while (x < cx1) {
                s += ink[y * rw + x]; c++; x += 2
            }
            rowInk[y] = if (c > 0) s / c else 0f
        }
        val win = max(3, (0.8f * sp).roundToInt())
        val nameY = nameCy - ry0
        var bestY = nameY.roundToInt()
        var bestScore = -1f
        val yFrom = max(win / 2, (nameY - 0.7f * sp).toInt())
        val yTo = min(rh - win / 2 - 1, (nameY + 0.7f * sp).toInt())
        for (c in yFrom..yTo) {
            var s = 0f
            for (y in c - win / 2..c + win / 2) s += rowInk[y]
            if (s > bestScore) {
                bestScore = s; bestY = c
            }
        }
        val yc = bestY

        // Waagerechte Grenzen der Kaestchen
        val bandTop = max(0, (yc - 0.35f * sp).toInt())
        val bandBot = min(rh, (yc + 0.35f * sp).toInt() + 1)
        val colInk = FloatArray(rw)
        for (x in 0 until rw) {
            var s = 0f
            for (y in bandTop until bandBot) s += ink[y * rw + x]
            colInk[x] = s / (bandBot - bandTop).coerceAtLeast(1)
        }
        val bgVals = mutableListOf<Float>()
        for (x in (xL - rx0 - 2 * sp).toInt() until (xL - rx0 - sp).toInt()) if (x in 0 until rw) bgVals += colInk[x]
        for (x in (xR - rx0 + sp).toInt() until (xR - rx0 + 2 * sp).toInt()) if (x in 0 until rw) bgVals += colInk[x]
        val bg = if (bgVals.isNotEmpty()) bgVals.sorted()[bgVals.size / 2] else colInk.sorted()[rw / 5]
        val thr = bg + 0.1f
        val runLen = max(3, (0.3f * sp).roundToInt())

        val pl = xL - rx0
        val pr = xR - rx0
        var left = pl.roundToInt()
        run {
            val from = max(0, (pl - 0.75f * sp).toInt())
            val to = min(rw - runLen, (pl + 0.75f * sp).toInt())
            for (x in from..to) {
                var ok = true
                for (k in 0 until runLen) if (colInk[x + k] <= thr) {
                    ok = false; break
                }
                if (ok) {
                    left = x; break
                }
            }
        }
        var right = pr.roundToInt()
        run {
            val from = min(rw - 1, (pr + 0.75f * sp).toInt())
            val to = max(runLen - 1, (pr - 0.75f * sp).toInt())
            var x = from
            while (x >= to) {
                var ok = true
                for (k in 0 until runLen) if (colInk[x - k] <= thr) {
                    ok = false; break
                }
                if (ok) {
                    right = x + 1; break
                }
                x--
            }
        }
        val expected = n * sp
        if (abs((right - left) - expected) > 0.12f * expected) {
            left = pl.roundToInt(); right = pr.roundToInt()
        }
        left = left.coerceIn(0, rw - 2)
        right = right.coerceIn(min(left + n, rw - 1), rw - 1)

        val bounds = cellBounds(colInk, left, right, n)
        val w = (right - left).toFloat() / n
        val h = w

        // Merkmale und Ausschnitte je Tag
        val hsv = FloatArray(3)
        val cells = mutableListOf<CellResult>()
        val noteTexts = Array(n) { StringBuilder() }

        // Zusaetze (WU, ST58) unter den Symbolen lesen
        readStripText(bmp, rx0 + left - 0.3f * w, ry0 + yc + 0.5f * h, rx0 + right + 0.3f * w, ry0 + yc + 1.35f * h, 120f / h, rx0, bounds, noteTexts, false)

        for (i in 0 until n) {
            val x0 = bounds[i]
            val x1 = bounds[i + 1]
            val cw = (x1 - x0).toFloat()
            val m = 0.08f * cw
            val fx0 = (x0 + m).toInt().coerceIn(0, rw - 1)
            val fx1 = (x1 - m).toInt().coerceIn(fx0 + 1, rw)
            val fy0 = (yc - h / 2 + m).toInt().coerceIn(0, rh - 1)
            val fy1 = (yc + h / 2 - m).toInt().coerceIn(fy0 + 1, rh)
            val feats = FloatArray(32)
            val midX = (fx0 + fx1) / 2
            val midY = (fy0 + fy1) / 2
            val counts = IntArray(4)
            for (y in fy0 until fy1) for (x in fx0 until fx1) {
                val q = (if (y < midY) 0 else 2) + (if (x < midX) 0 else 1)
                val idx = y * rw + x
                val cl = colorClass(rr[idx], gg[idx], bb[idx], hsv)
                feats[q * 8 + cl] += 1f
                counts[q]++
            }
            for (q in 0 until 4) for (c in 0 until 8) feats[q * 8 + c] /= counts[q].coerceAtLeast(1).toFloat()

            val icon = crop(bmp, rx0 + x0 - 2f, ry0 + yc - h / 2 - 2f, rx0 + x1 + 2f, ry0 + yc + h / 2 + 2f, 120)
            val note = crop(bmp, rx0 + x0 - 0.25f * cw, ry0 + yc + h / 2, rx0 + x1 + 0.25f * cw, ry0 + yc + 1.35f * h, 80)
            val time = readTime(bmp, rx0 + x0 - 1f, ry0 + yc - h / 2 - 1f, rx0 + x1 + 1f, ry0 + yc + h / 2 + 1f)
            cells += CellResult(
                i + 1, icon, note, feats,
                time?.text ?: "", noteTexts[i].toString().trim(),
                time?.img, time?.vec ?: FloatArray(TIME_W * TIME_H)
            )
        }
        return cells
    }


    const val TIME_W = 20
    const val TIME_H = 24

    private class TimeRead(val img: Bitmap, val vec: FloatArray, val text: String)

    /**
     * Schneidet den Uhrzeit-Bereich (rechts neben dem Buchstaben) aus, macht daraus
     * dunkle Schrift auf weissem Grund, vergroessert ihn und liest ihn einzeln.
     */
    private suspend fun readTime(bmp: Bitmap, l: Float, t: Float, r: Float, b: Float): TimeRead? {
        val x0 = l.toInt().coerceIn(0, bmp.width - 1)
        val y0 = t.toInt().coerceIn(0, bmp.height - 1)
        val x1 = r.toInt().coerceIn(x0 + 1, bmp.width)
        val y1 = b.toInt().coerceIn(y0 + 1, bmp.height)
        val w = x1 - x0
        val h = y1 - y0
        if (w < 8 || h < 8) return null
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, x0, y0, w, h)

        // Hintergrundfarbe des Symbols = Median im oberen Bereich
        val rs = mutableListOf<Int>()
        val gs = mutableListOf<Int>()
        val bs = mutableListOf<Int>()
        for (y in (h * 0.1f).toInt() until (h * 0.6f).toInt()) for (x in (w * 0.1f).toInt() until (w * 0.9f).toInt()) {
            val c = px[y * w + x]
            rs += Color.red(c); gs += Color.green(c); bs += Color.blue(c)
        }
        if (rs.isEmpty()) return null
        rs.sort(); gs.sort(); bs.sort()
        val br = rs[rs.size / 2].toFloat()
        val bgc = gs[gs.size / 2].toFloat()
        val bb = bs[bs.size / 2].toFloat()
        val d = FloatArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            val dr = Color.red(c) - br
            val dg = Color.green(c) - bgc
            val db = Color.blue(c) - bb
            d[i] = sqrt(dr * dr + dg * dg + db * db)
        }

        // Farbiges Quadrat (ohne gelben Wunsch-Balken und Nachbarn) eingrenzen
        var r0 = -1
        var r1 = -1
        for (y in 0 until h) {
            var near = 0
            for (x in 0 until w) if (d[y * w + x] < 60f) near++
            if (near > 0.3f * w) {
                if (r0 < 0) r0 = y
                r1 = y + 1
            }
        }
        if (r0 < 0) {
            r0 = 0; r1 = h
        }
        var c0 = -1
        var c1 = -1
        for (x in 0 until w) {
            var near = 0
            for (y in r0 until r1) if (d[y * w + x] < 60f) near++
            if (near > 0.3f * (r1 - r0)) {
                if (c0 < 0) c0 = x
                c1 = x + 1
            }
        }
        if (c0 < 0) {
            c0 = 0; c1 = w
        }
        val cs = c0 + ((c1 - c0) * 0.42f).toInt()
        val sw = c1 - cs
        val sh = r1 - r0
        if (sw < 4 || sh < 4) return null

        val vals = mutableListOf<Float>()
        for (y in r0 until r1) for (x in cs until c1) vals += d[y * w + x]
        vals.sort()
        val p95 = max(30f, vals[(vals.size * 0.95f).toInt().coerceAtMost(vals.size - 1)])
        val m = FloatArray(sw * sh)
        val small = IntArray(sw * sh)
        for (y in 0 until sh) for (x in 0 until sw) {
            val v = ((d[(y + r0) * w + x + cs] - 0.25f * p95) / (0.6f * p95)).coerceIn(0f, 1f)
            m[y * sw + x] = v
            val g = (255 - v * 255).toInt()
            small[y * sw + x] = Color.rgb(g, g, g)
        }

        // Muster fuer das Wiedererkennen
        val vec = FloatArray(TIME_W * TIME_H)
        for (ty in 0 until TIME_H) for (tx in 0 until TIME_W) {
            val ya = ty * sh / TIME_H
            val yb = max(ya + 1, (ty + 1) * sh / TIME_H)
            val xa = tx * sw / TIME_W
            val xb = max(xa + 1, (tx + 1) * sw / TIME_W)
            var s = 0f
            var c = 0
            for (y in ya until min(yb, sh)) for (x in xa until min(xb, sw)) {
                s += m[y * sw + x]; c++
            }
            vec[ty * TIME_W + tx] = if (c > 0) s / c else 0f
        }

        // Vergroessern und mit weissem Rand versehen
        val smallBmp = Bitmap.createBitmap(small, sw, sh, Bitmap.Config.ARGB_8888)
        val targetH = 160
        val scaledW = max(1, sw * targetH / sh)
        val scaled = Bitmap.createScaledBitmap(smallBmp, scaledW, targetH, true)
        if (scaled !== smallBmp) smallBmp.recycle()
        val pad = 28
        val out = Bitmap.createBitmap(scaledW + 2 * pad, targetH + 2 * pad, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(scaled, pad.toFloat(), pad.toFloat(), null)
        scaled.recycle()

        val text = try {
            ocr(out).text.replace('\n', ' ').trim()
        } catch (e: Exception) {
            ""
        }
        return TimeRead(out, vec, text)
    }

    private fun whiteBalance(px: IntArray): FloatArray {
        val hist = Array(3) { IntArray(256) }
        var cnt = 0
        var i = 0
        while (i < px.size) {
            val c = px[i]
            hist[0][Color.red(c)]++
            hist[1][Color.green(c)]++
            hist[2][Color.blue(c)]++
            cnt++
            i += 3
        }
        val out = FloatArray(3)
        for (ch in 0 until 3) {
            val target = cnt * 0.97f
            var acc = 0
            var v = 255
            for (k in 0 until 256) {
                acc += hist[ch][k]
                if (acc >= target) {
                    v = k; break
                }
            }
            out[ch] = max(60, v).toFloat()
        }
        return out
    }

    /** Findet die Grenzen zwischen den Kaestchen (helle Luecken), gleichmaessig verteilt. */
    private fun cellBounds(colInk: FloatArray, left: Int, right: Int, n: Int): IntArray {
        val w = (right - left).toFloat() / n
        val sm = FloatArray(colInk.size)
        for (x in colInk.indices) {
            var s = 0f
            var c = 0
            for (k in -1..1) {
                val xx = x + k
                if (xx in colInk.indices) {
                    s += colInk[xx]; c++
                }
            }
            sm[x] = s / c
        }
        val lam = 2f
        val positions = ArrayList<IntArray>()
        val costs = ArrayList<FloatArray>()
        val backs = ArrayList<IntArray>()
        positions += intArrayOf(left)
        costs += floatArrayOf(0f)
        backs += intArrayOf(-1)
        for (i in 1..n) {
            val pos: IntArray = if (i == n) intArrayOf(right) else {
                val e = left + i * w
                val a = (e - 0.25f * w).roundToInt()
                val b = (e + 0.25f * w).roundToInt()
                IntArray(b - a + 1) { a + it }
            }
            val cost = FloatArray(pos.size) { Float.MAX_VALUE }
            val back = IntArray(pos.size) { -1 }
            val pPos = positions[i - 1]
            val pCost = costs[i - 1]
            for (k in pos.indices) {
                val p = pos[k]
                for (j in pPos.indices) {
                    if (pCost[j] == Float.MAX_VALUE) continue
                    val wd = (p - pPos[j]).toFloat()
                    if (wd < 0.8f * w || wd > 1.2f * w) continue
                    val d = (wd - w) / w
                    val c = pCost[j] + lam * d * d + (if (i < n && p in sm.indices) sm[p] else 0f)
                    if (c < cost[k]) {
                        cost[k] = c; back[k] = j
                    }
                }
            }
            positions += pos
            costs += cost
            backs += back
        }
        val result = IntArray(n + 1)
        if (costs[n][0] == Float.MAX_VALUE) {
            for (i in 0..n) result[i] = (left + i * w).roundToInt()
            return result
        }
        var k = 0
        for (i in n downTo 0) {
            result[i] = positions[i][k]
            k = backs[i][k]
            if (k < 0) k = 0
        }
        return result
    }

    private fun colorClass(r: Int, g: Int, b: Int, hsv: FloatArray): Int {
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val v = mx / 255f
        if ((mx - mn) / 255f < 0.15f) return if (v > 0.7f) 0 else 1
        Color.RGBToHSV(r, g, b, hsv)
        val hue = hsv[0]
        return when {
            hue >= 330f || hue < 25f -> if (v < 0.55f) 3 else 4
            hue < 75f -> 5
            hue < 170f -> 6
            hue < 270f -> 7
            else -> 4
        }
    }

    private fun crop(bmp: Bitmap, l: Float, t: Float, r: Float, b: Float, targetH: Int): Bitmap {
        val x0 = l.toInt().coerceIn(0, bmp.width - 1)
        val y0 = t.toInt().coerceIn(0, bmp.height - 1)
        val x1 = r.toInt().coerceIn(x0 + 1, bmp.width)
        val y1 = b.toInt().coerceIn(y0 + 1, bmp.height)
        val part = Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
        val f = targetH.toFloat() / part.height
        val out = Bitmap.createScaledBitmap(part, (part.width * f).roundToInt().coerceAtLeast(1), targetH, true)
        if (out !== part) part.recycle()
        return out
    }

    /** Liest Text aus einem Streifen und ordnet ihn den Tagen zu. */
    private suspend fun readStripText(
        bmp: Bitmap, l: Float, t: Float, r: Float, b: Float, scale: Float,
        rx0: Int, bounds: IntArray, out: Array<StringBuilder>, symbols: Boolean
    ) {
        val x0 = l.toInt().coerceIn(0, bmp.width - 1)
        val y0 = t.toInt().coerceIn(0, bmp.height - 1)
        val x1 = r.toInt().coerceIn(x0 + 1, bmp.width)
        val y1 = b.toInt().coerceIn(y0 + 1, bmp.height)
        val part = Bitmap.createBitmap(bmp, x0, y0, x1 - x0, y1 - y0)
        val f = min(scale, 8000f / part.width).coerceAtLeast(1f)
        val big = Bitmap.createScaledBitmap(part, (part.width * f).roundToInt(), (part.height * f).roundToInt(), true)
        if (big !== part) part.recycle()
        val text = try {
            ocr(big)
        } catch (e: Exception) {
            null
        } finally {
            big.recycle()
        }
        if (text == null) return

        fun cellOf(cx: Float): Int {
            val rx = x0 + cx / f - rx0
            for (i in 0 until bounds.size - 1) if (rx >= bounds[i] && rx < bounds[i + 1]) return i
            return -1
        }

        for (block in text.textBlocks) for (line in block.lines) for (el in line.elements) {
            if (symbols && el.symbols.isNotEmpty()) {
                for (s in el.symbols) {
                    val box = s.boundingBox ?: continue
                    val i = cellOf(box.exactCenterX())
                    if (i >= 0) out[i].append(s.text)
                }
            } else {
                val box = el.boundingBox ?: continue
                val i = cellOf(box.exactCenterX())
                if (i >= 0) out[i].append(el.text).append(' ')
            }
        }
    }
}
