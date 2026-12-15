@file:OptIn(ExperimentalMaterial3Api::class)

package de.sampanzee.dienstplanscanner

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        setContent {
            AppTheme { App() }
        }
    }
}

data class ScanState(val year: Int, val month: Int, val entries: List<DayEntry>, val info: String = "")

private val green = Color(0xFF2E7D32)
private val yellow = Color(0xFFF9A825)
private val red = Color(0xFFC62828)
private val weekdays = listOf("Mo", "Di", "Mi", "Do", "Fr", "Sa", "So")

@Composable
fun AppTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
    } else {
        if (dark) darkColorScheme() else lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

fun hasCalendarPermission(ctx: Context): Boolean =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED

@Composable
fun rememberCalendarAccess(onDenied: () -> Unit, onGranted: () -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val granted by rememberUpdatedState(onGranted)
    val denied by rememberUpdatedState(onDenied)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.isNotEmpty() && res.values.all { it }) granted() else denied()
    }
    return {
        if (hasCalendarPermission(ctx)) granted()
        else launcher.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
    }
}

fun monthTitle(year: Int, month: Int): String =
    java.time.Month.of(month).getDisplayName(TextStyle.FULL, Locale.GERMAN) + " " + year

// ====================================================================== Grundgeruest

@Composable
fun App() {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var dienste by remember { mutableStateOf(Store.loadDienste()) }
    var scan by remember { mutableStateOf<ScanState?>(null) }
    val setDienste: (List<Dienst>) -> Unit = { l ->
        dienste = l
        Store.saveDienste(l)
    }

    Scaffold(
        topBar = {
            TopAppBar(title = {
                Text(
                    when (tab) {
                        0 -> "Dienstplan-Scanner"
                        1 -> "Dienste"
                        else -> "Einstellungen"
                    }
                )
            })
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(selected = tab == 0, onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) }, label = { Text("Scannen") })
                NavigationBarItem(selected = tab == 1, onClick = { tab = 1 },
                    icon = { Icon(Icons.Filled.List, contentDescription = null) }, label = { Text("Dienste") })
                NavigationBarItem(selected = tab == 2, onClick = { tab = 2 },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) }, label = { Text("Einstellungen") })
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (tab) {
                0 -> ScanScreen(dienste, setDienste, scan, { scan = it }, { tab = 2 })
                1 -> DiensteScreen(dienste, setDienste)
                else -> SettingsScreen(dienste, setDienste)
            }
        }
    }
}

// ====================================================================== Scannen

@Composable
fun ScanScreen(
    dienste: List<Dienst>,
    setDienste: (List<Dienst>) -> Unit,
    scan: ScanState?,
    setScan: (ScanState?) -> Unit,
    goSettings: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf<String?>(null) }
    var photoUri by rememberSaveable { mutableStateOf<String?>(null) }
    val name = Store.name

    val startScan: (Uri, Boolean) -> Unit = { uri, deleteAfter ->
        scope.launch {
            busy = true; error = null; done = null
            try {
                val r = Scanner.scan(ctx, uri, Store.name)
                val fallback = YearMonth.now().plusMonths(1)
                val y = r.year ?: fallback.year
                val m = r.month ?: fallback.monthValue
                val entries = Classifier.buildEntries(r.cells, dienste)
                val info = if (r.year == null || r.month == null)
                    "Monat wurde nicht erkannt – bitte oben prüfen." else ""
                setScan(ScanState(y, m, entries, info))
            } catch (e: ScanException) {
                error = e.message
            } catch (e: Exception) {
                error = "Fehler beim Auslesen: ${e.message ?: e.javaClass.simpleName}"
            } finally {
                busy = false
                if (deleteAfter) File(File(ctx.cacheDir, "photos"), "scan.jpg").delete()
            }
        }
    }

    val takePicture = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val u = photoUri
        if (ok && u != null) startScan(Uri.parse(u), true)
    }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) startScan(uri, false)
    }

    if (scan != null) {
        ReviewScreen(scan, dienste, setDienste, setScan, onDone = { msg ->
            done = msg
            setScan(null)
        })
        return
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        done?.let {
            Card(Modifier.fillMaxWidth()) {
                Text("✔ $it", Modifier.padding(16.dp), color = green, fontWeight = FontWeight.Bold)
            }
        }
        if (name.isBlank()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Bitte zuerst in den Einstellungen deinen Namen eintragen – so, wie er im Dienstplan steht.")
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = goSettings) { Text("Zu den Einstellungen") }
                }
            }
        }
        Text("Dienstplan fotografieren", style = MaterialTheme.typography.titleLarge)
        Text(
            "Die App sucht im Foto die Zeile mit dem Namen „${name.ifBlank { "…" }}“, liest nur diese Zeile aus " +
                "und verwirft den Rest sofort. Danach kannst du alles prüfen und in deinen Kalender eintragen."
        )
        Button(
            onClick = {
                val dir = File(ctx.cacheDir, "photos").apply { mkdirs() }
                val f = File(dir, "scan.jpg")
                if (f.exists()) f.delete()
                val u = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
                photoUri = u.toString()
                takePicture.launch(u)
            },
            enabled = name.isNotBlank() && !busy,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Foto aufnehmen") }
        OutlinedButton(
            onClick = { pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            enabled = name.isNotBlank() && !busy,
            modifier = Modifier.fillMaxWidth()
        ) { Text("Vorhandenes Foto auswählen") }
        if (busy) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Text("Plan wird ausgelesen …")
            }
        }
        error?.let { Text(it, color = red) }
        HorizontalDivider()
        Text("Tipps für ein gutes Foto", fontWeight = FontWeight.Bold)
        Text(
            "• Plan flach hinlegen und von oben fotografieren\n" +
                "• Ganze Breite mit allen Tagen (01 bis 31) aufs Bild\n" +
                "• Kopfzeile mit Monat und Tageszahlen muss drauf sein\n" +
                "• Gutes Licht, keine Schatten, kein Blitz\n" +
                "• Handy quer halten, dann sind die Symbole größer"
        )
    }
}

@Composable
fun ReviewScreen(
    scan: ScanState,
    dienste: List<Dienst>,
    setDienste: (List<Dienst>) -> Unit,
    setScan: (ScanState?) -> Unit,
    onDone: (String) -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var editIndex by remember { mutableStateOf(-1) }
    var confirmUnsure by remember { mutableStateOf(false) }
    var pickCalendar by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var zoom by remember { mutableStateOf<DayEntry?>(null) }
    val byId = dienste.associateBy { it.id }
    val applyUpdate: (Int, DayEntry) -> Unit = { idx, updated ->
        val list = scan.entries.toMutableList()
        list[idx] = updated
        val (result, c) = Classifier.reclassify(list, dienste)
        val info = if (c > 0) "$c weitere Tage wurden neu zugeordnet – gelbe bitte kurz prüfen." else ""
        setScan(scan.copy(entries = result, info = info))
    }
    val ym = YearMonth.of(scan.year, scan.month)

    val unknown = scan.entries.count { !it.skip && (it.dienstId == null || byId[it.dienstId] == null) }
    val unsure = scan.entries.count { !it.skip && it.status == Status.UNSURE }

    val doImport: () -> Unit = {
        scope.launch {
            busy = true
            val result = withContext(Dispatchers.IO) {
                val ids = Store.eventIds()
                var count = 0
                var learned = dienste
                for (e in scan.entries) {
                    if (e.cell.day > ym.lengthOfMonth()) continue
                    val date = LocalDate.of(scan.year, scan.month, e.cell.day)
                    val key = date.toString()
                    ids[key]?.forEach { CalendarHelper.delete(ctx, it) }
                    ids.remove(key)
                    val d = byId[e.dienstId ?: ""] ?: continue
                    if (e.skip) continue
                    learned = learned.map { if (it.id == d.id) Store.addSample(it, e.cell.features, e.cell.timeVec, e.cell.icon) else it }
                    if (!d.enabled) continue
                    val suffix = if (e.extra.isNotBlank()) " ${e.extra}" else ""
                    val desc = buildString {
                        if (e.wish) append("Wunschdienst\n")
                        append("Eingetragen mit dem Dienstplan-Scanner")
                    }
                    val newIds = mutableListOf<Long>()
                    try {
                        if (d.allDay) {
                            CalendarHelper.insert(ctx, Store.calendarId, date, true, "00:00", "00:00", false, d.name + suffix, desc)
                                ?.let { newIds += it }
                        } else {
                            for (p in d.parts()) {
                                CalendarHelper.insert(ctx, Store.calendarId, date, false, p.start, p.end, p.nextDay, p.title + suffix, desc)
                                    ?.let { newIds += it }
                            }
                        }
                    } catch (ex: Exception) {
                        // einzelner Fehler: weiter mit den anderen Tagen
                    }
                    if (newIds.isNotEmpty()) {
                        ids[key] = newIds; count += newIds.size
                    }
                }
                Store.saveEventIds(ids)
                Pair(count, learned)
            }
            setDienste(result.second)
            busy = false
            onDone("${result.first} Termine für ${monthTitle(scan.year, scan.month)} in „${Store.calendarName}“ eingetragen. Das Foto wurde verworfen.")
        }
    }
    val startImport = rememberCalendarAccess(
        onDenied = { message = "Ohne Kalender-Berechtigung kann die App nichts eintragen. Bitte die Berechtigung erlauben." },
        onGranted = {
            if (Store.calendarId < 0) pickCalendar = true else doImport()
        }
    )

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                val p = ym.minusMonths(1); setScan(scan.copy(year = p.year, month = p.monthValue, info = ""))
            }) { Text("‹", style = MaterialTheme.typography.titleLarge) }
            Text(monthTitle(scan.year, scan.month), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = {
                val p = ym.plusMonths(1); setScan(scan.copy(year = p.year, month = p.monthValue, info = ""))
            }) { Text("›", style = MaterialTheme.typography.titleLarge) }
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            if (scan.info.isNotBlank()) Text(scan.info, color = yellow)
            Text(
                when {
                    unknown > 0 -> "$unknown Tage unbekannt (rot) – bitte antippen und zuordnen."
                    unsure > 0 -> "$unsure Tage bitte prüfen (gelb). Zum Ändern einen Tag antippen."
                    else -> "Alles erkannt. Zum Ändern einen Tag antippen."
                },
                style = MaterialTheme.typography.bodyMedium
            )
            message?.let { Text(it, color = red) }
            TextButton(onClick = { shareDiagnostic(ctx, scan) }) { Text("Diagnosebild teilen (für Fehlersuche)") }
        }
        LazyColumn(Modifier.weight(1f)) {
            itemsIndexed(scan.entries) { i, e ->
                DayRow(
                    scan, e, byId[e.dienstId ?: ""],
                    onZoom = { zoom = it },
                    onConfirm = { applyUpdate(i, e.copy(status = Status.MANUAL)) }
                ) { editIndex = i }
                HorizontalDivider()
            }
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = { setScan(null) }, enabled = !busy) { Text("Verwerfen") }
            Button(
                onClick = {
                    message = null
                    if (unsure > 0) confirmUnsure = true else startImport()
                },
                enabled = unknown == 0 && !busy,
                modifier = Modifier.weight(1f)
            ) { Text(if (busy) "Wird eingetragen …" else "In Kalender eintragen") }
        }
    }
    zoom?.let { ZoomOverlay(it) }
    }

    if (editIndex >= 0 && editIndex < scan.entries.size) {
        val idx = editIndex
        val entry = scan.entries[idx]
        DayDialog(
            date = LocalDate.of(scan.year, scan.month, entry.cell.day.coerceAtMost(ym.lengthOfMonth())),
            entry = entry,
            dienste = dienste,
            onDismiss = { editIndex = -1 },
            onNewDienst = { d -> setDienste(dienste + d) },
            onSave = { updated, _ ->
                applyUpdate(idx, updated)
                editIndex = -1
            }
        )
    }
    if (confirmUnsure) {
        AlertDialog(
            onDismissRequest = { confirmUnsure = false },
            title = { Text("Noch $unsure gelbe Tage") },
            text = { Text("Bitte vergleiche die gelb markierten Tage mit dem Bildausschnitt daneben. Trotzdem jetzt eintragen?") },
            confirmButton = { TextButton(onClick = { confirmUnsure = false; startImport() }) { Text("Eintragen") } },
            dismissButton = { TextButton(onClick = { confirmUnsure = false }) { Text("Prüfen") } }
        )
    }
    if (pickCalendar) {
        CalendarPickerDialog(
            onDismiss = { pickCalendar = false },
            onPicked = { c ->
                Store.calendarId = c.id
                Store.calendarName = "${c.name} (${c.account})"
                pickCalendar = false
                doImport()
            }
        )
    }
}

@Composable
fun DayRow(
    scan: ScanState,
    e: DayEntry,
    d: Dienst?,
    onZoom: (DayEntry?) -> Unit,
    onConfirm: () -> Unit,
    onClick: () -> Unit
) {
    val ym = YearMonth.of(scan.year, scan.month)
    val valid = e.cell.day <= ym.lengthOfMonth()
    val date = if (valid) LocalDate.of(scan.year, scan.month, e.cell.day) else null
    val statusColor = when {
        e.skip -> Color.Gray
        d == null -> red
        e.status == Status.UNSURE -> yellow
        else -> green
    }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(6.dp).height(76.dp).background(statusColor))
        Spacer(Modifier.width(8.dp))
        Column(Modifier.width(52.dp)) {
            Text(date?.let { weekdays[it.dayOfWeek.value - 1] } ?: "–", fontWeight = FontWeight.Bold)
            Text(String.format(Locale.GERMAN, "%02d.%02d.", e.cell.day, scan.month), style = MaterialTheme.typography.bodySmall)
        }
        Image(
            bitmap = e.cell.icon.asImageBitmap(),
            contentDescription = null,
            modifier = Modifier
                .height(76.dp)
                .widthIn(max = 104.dp)
                .pointerInput(e) {
                    detectTapGestures(
                        onPress = {
                            tryAwaitRelease()
                            onZoom(null)
                        },
                        onLongPress = { onZoom(e) },
                        onTap = { onClick() }
                    )
                },
            contentScale = ContentScale.Fit
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            when {
                e.skip -> Text("wird nicht eingetragen", color = Color.Gray)
                d == null -> Text("Unbekannt – bitte antippen", color = red, fontWeight = FontWeight.Bold)
                else -> {
                    val title = if (e.extra.isNotBlank()) "${d.name} ${e.extra}" else d.name
                    Text(title, fontWeight = FontWeight.Bold)
                    val parts = mutableListOf(d.timeText())
                    if (e.wish) parts += "Wunschdienst"
                    if (!d.enabled) parts += "nicht im Kalender"
                    Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                    if (!d.allDay) {
                        val read = e.cell.digits
                        Text(
                            (if (read.isNotEmpty()) "gelesen: $read" else "Uhrzeit nicht gelesen") +
                                (if (e.reason.isNotBlank()) " · ${e.reason}" else ""),
                            style = MaterialTheme.typography.labelSmall, color = Color.Gray
                        )
                    }
                }
            }
        }
        if (!e.skip && d != null && e.status == Status.UNSURE) {
            // Gelb, aber richtig: mit einem Tipp bestaetigen
            IconButton(onClick = onConfirm) {
                Icon(Icons.Filled.Check, contentDescription = "Bestätigen", tint = green, modifier = Modifier.size(32.dp))
            }
        } else if (!e.skip && e.status != Status.MANUAL && e.similarity > 0) {
            Text("${e.similarity} %", style = MaterialTheme.typography.labelSmall, color = Color.Gray)
        }
    }
}

@Composable
fun DayDialog(
    date: LocalDate,
    entry: DayEntry,
    dienste: List<Dienst>,
    onDismiss: () -> Unit,
    onNewDienst: (Dienst) -> Unit,
    onSave: (DayEntry, Dienst?) -> Unit
) {
    var selected by remember { mutableStateOf(entry.dienstId) }
    var skip by remember { mutableStateOf(entry.skip) }
    var extra by remember { mutableStateOf(entry.extra) }
    var wish by remember { mutableStateOf(entry.wish) }
    var showNew by remember { mutableStateOf(false) }
    val chosen = dienste.firstOrNull { it.id == selected }
    val saveWith: (String?, Boolean) -> Unit = { id, sk ->
        onSave(
            entry.copy(
                dienstId = if (sk) entry.dienstId else id,
                skip = sk,
                extra = extra.trim(),
                wish = wish,
                status = Status.MANUAL
            ),
            if (sk) null else dienste.firstOrNull { it.id == id }
        )
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${weekdays[date.dayOfWeek.value - 1]}, ${String.format(Locale.GERMAN, "%02d.%02d.%d", date.dayOfMonth, date.monthValue, date.year)}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(entry.cell.icon.asImageBitmap(), null, Modifier.height(140.dp), contentScale = ContentScale.Fit)
                    Spacer(Modifier.width(12.dp))
                    Image(entry.cell.note.asImageBitmap(), null, Modifier.height(52.dp), contentScale = ContentScale.Fit)
                }
                entry.cell.timeImg?.let { ti ->
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Image(ti.asImageBitmap(), null, Modifier.height(90.dp), contentScale = ContentScale.Fit)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            "Gelesen: " + entry.cell.iconText.ifBlank { "–" },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = extra, onValueChange = { extra = it },
                    label = { Text("Zusatz im Titel (z. B. ST58)") }, singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(Modifier.clickable { wish = !wish }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = wish, onCheckedChange = { wish = it })
                    Text("Wunschdienst (als Notiz im Termin)")
                }
                Spacer(Modifier.height(8.dp))
                Text("Welcher Dienst ist das? (Antippen übernimmt sofort)", fontWeight = FontWeight.Bold)
                dienste.forEach { d ->
                    Row(
                        Modifier.fillMaxWidth().clickable { saveWith(d.id, false) },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = !skip && selected == d.id, onClick = { saveWith(d.id, false) })
                        Column {
                            Text(d.name)
                            Text(d.timeText(), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().clickable { saveWith(null, true) }, verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = skip, onClick = { saveWith(null, true) })
                    Text("Nicht eintragen")
                }
                TextButton(onClick = { showNew = true }) { Text("+ Neuen Dienst anlegen") }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        entry.copy(
                            dienstId = if (skip) entry.dienstId else selected,
                            skip = skip,
                            extra = extra.trim(),
                            wish = wish,
                            status = Status.MANUAL
                        ),
                        if (skip) null else chosen
                    )
                },
                enabled = skip || chosen != null
            ) { Text("Übernehmen") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
    if (showNew) {
        DienstEditDialog(
            initial = null,
            onDismiss = { showNew = false },
            onSave = { d ->
                onNewDienst(d)
                showNew = false
                onSave(
                    entry.copy(dienstId = d.id, skip = false, extra = extra.trim(), wish = wish, status = Status.MANUAL),
                    d
                )
            },
            onDelete = null
        )
    }
}

@Composable
fun CalendarPickerDialog(onDismiss: () -> Unit, onPicked: (CalendarHelper.Cal) -> Unit) {
    val ctx = LocalContext.current
    val cals = remember {
        try {
            CalendarHelper.list(ctx)
        } catch (e: Exception) {
            emptyList()
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("In welchen Kalender?") },
        text = {
            if (cals.isEmpty()) {
                Text("Es wurde kein Kalender gefunden, in den die App schreiben darf. Ist auf dem Handy ein Google-Konto mit Kalender eingerichtet?")
            } else {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    cals.forEach { c ->
                        Column(Modifier.fillMaxWidth().clickable { onPicked(c) }.padding(vertical = 10.dp)) {
                            Text(c.name, fontWeight = if (c.primary) FontWeight.Bold else FontWeight.Normal)
                            Text(c.account, style = MaterialTheme.typography.bodySmall)
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
}

// ====================================================================== Dienste

@Composable
fun DiensteScreen(dienste: List<Dienst>, setDienste: (List<Dienst>) -> Unit) {
    var edit by remember { mutableStateOf<Dienst?>(null) }
    var creating by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        Text(
            "Hier legst du fest, wie ein Symbol aus dem Plan im Kalender heißen soll und welche Uhrzeit es hat. " +
                "Das Bild neben dem Namen lernt die App beim Eintragen von selbst.",
            Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium
        )
        LazyColumn(Modifier.weight(1f)) {
            items(dienste, key = { it.id }) { d ->
                val thumb = remember(d.thumb) { Store.decodeThumb(d.thumb) }
                Row(
                    Modifier.fillMaxWidth().clickable { edit = d }.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (thumb != null) {
                        Image(thumb.asImageBitmap(), null, Modifier.size(48.dp), contentScale = ContentScale.Fit)
                    } else {
                        Box(Modifier.size(48.dp).background(Color(0x22888888)), contentAlignment = Alignment.Center) { Text("?") }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(d.name, fontWeight = FontWeight.Bold)
                        Text(d.timeText(), style = MaterialTheme.typography.bodySmall)
                        val more = mutableListOf<String>()
                        if (!d.enabled) more += "wird nicht eingetragen"
                        more += if (d.samples.isEmpty()) "noch nicht gelernt" else "${d.samples.size} Bilder gelernt"
                        Text(more.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    }
                }
                HorizontalDivider()
            }
        }
        Button(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().padding(12.dp)) { Text("+ Neuer Dienst") }
    }

    edit?.let { d ->
        DienstEditDialog(
            initial = d,
            onDismiss = { edit = null },
            onSave = { nd -> setDienste(dienste.map { if (it.id == nd.id) nd else it }); edit = null },
            onDelete = { setDienste(dienste.filter { it.id != d.id }); edit = null }
        )
    }
    if (creating) {
        DienstEditDialog(
            initial = null,
            onDismiss = { creating = false },
            onSave = { nd -> setDienste(dienste + nd); creating = false },
            onDelete = null
        )
    }
}

/** Wandelt "8", "8:00", "08.30" in "08:00" / "08:30" um; null bei Unsinn. */
fun normalizeTime(s: String): String? {
    val m = Regex("^\\s*(\\d{1,2})(?:[:.](\\d{2}))?\\s*(?:Uhr)?\\s*$").find(s) ?: return null
    val h = m.groupValues[1].toInt()
    val min = if (m.groupValues[2].isEmpty()) 0 else m.groupValues[2].toInt()
    if (h > 23 || min > 59) return null
    return String.format(Locale.GERMAN, "%02d:%02d", h, min)
}

@Composable
fun DienstEditDialog(
    initial: Dienst?,
    onDismiss: () -> Unit,
    onSave: (Dienst) -> Unit,
    onDelete: (() -> Unit)?
) {
    var name by remember { mutableStateOf(initial?.name ?: "") }
    var allDay by remember { mutableStateOf(initial?.allDay ?: false) }
    var start by remember { mutableStateOf(initial?.start ?: "08:00") }
    var end by remember { mutableStateOf(initial?.end ?: "16:00") }
    var enabled by remember { mutableStateOf(initial?.enabled ?: true) }
    var nextDay by remember { mutableStateOf(initial?.endNextDay ?: false) }
    var part2 by remember { mutableStateOf(initial?.part2 ?: false) }
    var name2 by remember { mutableStateOf(initial?.name2 ?: "Bereitschaft") }
    var start2 by remember { mutableStateOf(initial?.start2 ?: "16:00") }
    var end2 by remember { mutableStateOf(initial?.end2 ?: "08:00") }
    var nextDay2 by remember { mutableStateOf(initial?.end2NextDay ?: false) }
    var clearSamples by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val st = normalizeTime(start)
    val en = normalizeTime(end)
    val st2 = normalizeTime(start2)
    val en2 = normalizeTime(end2)
    val valid = name.isNotBlank() && (allDay || (st != null && en != null && (!part2 || (st2 != null && en2 != null))))
    // Ende vor/gleich Beginn -> zwingend naechster Tag
    val forcedNext = st != null && en != null && en <= st
    val forcedNext2 = st2 != null && en2 != null && en2 <= st2

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial == null) "Neuer Dienst" else "Dienst bearbeiten") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it },
                    label = { Text("Name im Kalender") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Ganztägig", Modifier.weight(1f))
                    Switch(checked = allDay, onCheckedChange = { allDay = it })
                }
                if (!allDay) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = start, onValueChange = { start = it }, label = { Text("Beginn") },
                            singleLine = true, isError = st == null, modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = end, onValueChange = { end = it }, label = { Text("Ende") },
                            singleLine = true, isError = en == null, modifier = Modifier.weight(1f)
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Ende erst am nächsten Tag", Modifier.weight(1f))
                        Switch(checked = forcedNext || nextDay, onCheckedChange = { nextDay = it }, enabled = !forcedNext)
                    }
                    Text("Uhrzeit z. B. 8:00 oder 16:30.", style = MaterialTheme.typography.bodySmall)
                    HorizontalDivider()
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Geteilter Dienst")
                            Text("z. B. Frühdienst, Pause, dann Bereitschaft", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(checked = part2, onCheckedChange = { part2 = it })
                    }
                    if (part2) {
                        OutlinedTextField(
                            value = name2, onValueChange = { name2 = it },
                            label = { Text("Name 2. Teil im Kalender") }, singleLine = true, modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = start2, onValueChange = { start2 = it }, label = { Text("Beginn") },
                                singleLine = true, isError = st2 == null, modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = end2, onValueChange = { end2 = it }, label = { Text("Ende") },
                                singleLine = true, isError = en2 == null, modifier = Modifier.weight(1f)
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Ende erst am nächsten Tag", Modifier.weight(1f))
                            Switch(checked = forcedNext2 || nextDay2, onCheckedChange = { nextDay2 = it }, enabled = !forcedNext2)
                        }
                        Text("Beide Teile werden als eigene Termine eingetragen.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("In den Kalender eintragen", Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                if (initial != null && initial.samples.isNotEmpty()) {
                    Row(Modifier.clickable { clearSamples = !clearSamples }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = clearSamples, onCheckedChange = { clearSamples = it })
                        Text("Gelernte Bilder löschen (${initial.samples.size})")
                    }
                }
                if (onDelete != null) {
                    TextButton(onClick = { confirmDelete = true }) { Text("Dienst löschen", color = red) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val base = initial ?: Dienst(name = name.trim(), allDay = allDay)
                onSave(
                    base.copy(
                        name = name.trim(),
                        allDay = allDay,
                        start = st ?: base.start,
                        end = en ?: base.end,
                        enabled = enabled,
                        endNextDay = nextDay && !forcedNext,
                        part2 = part2 && !allDay,
                        name2 = name2.trim(),
                        start2 = st2 ?: base.start2,
                        end2 = en2 ?: base.end2,
                        end2NextDay = nextDay2 && !forcedNext2,
                        samples = if (clearSamples) emptyList() else base.samples,
                        thumb = if (clearSamples) null else base.thumb
                    )
                )
            }, enabled = valid) { Text("Speichern") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } }
    )
    if (confirmDelete && onDelete != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Dienst löschen?") },
            text = { Text("„$name“ wird gelöscht. Bereits eingetragene Termine bleiben im Kalender.") },
            confirmButton = { TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("Löschen", color = red) } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } }
        )
    }
}

// ====================================================================== Einstellungen

@Composable
fun SettingsScreen(dienste: List<Dienst>, setDienste: (List<Dienst>) -> Unit) {
    val ctx = LocalContext.current
    var name by remember { mutableStateOf(Store.name) }
    var calName by remember { mutableStateOf(Store.calendarName) }
    var pick by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val askCalendar = rememberCalendarAccess(
        onDenied = { msg = "Ohne Kalender-Berechtigung kann die App nichts eintragen." },
        onGranted = { pick = true }
    )
    val version = remember {
        try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Dein Name", fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = name,
            onValueChange = { name = it; Store.name = it.trim() },
            label = { Text("So wie im Dienstplan, z. B. Nachname") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            "Der Nachname reicht meistens. Nur wenn es ihn im Plan zweimal gibt, zusätzlich den Vornamen eintragen.",
            style = MaterialTheme.typography.bodySmall
        )
        HorizontalDivider()
        Text("Kalender", fontWeight = FontWeight.Bold)
        Text(calName.ifBlank { "Noch nicht ausgewählt" })
        OutlinedButton(onClick = { msg = null; askCalendar() }) { Text("Kalender auswählen") }
        msg?.let { Text(it, color = red) }
        HorizontalDivider()
        Text("Datenschutz", fontWeight = FontWeight.Bold)
        Text(
            "Die App hat keinen Zugriff aufs Internet. Das Foto wird nur auf dem Handy ausgewertet und danach gelöscht. " +
                "Gespeichert werden nur die Symbole deiner eigenen Zeile, damit die App sie beim nächsten Mal wiedererkennt.",
            style = MaterialTheme.typography.bodyMedium
        )
        HorizontalDivider()
        OutlinedButton(onClick = { confirmReset = true }) { Text("Gelernte Symbole zurücksetzen") }
        Text("Version $version", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
    }

    if (pick) {
        CalendarPickerDialog(
            onDismiss = { pick = false },
            onPicked = { c ->
                Store.calendarId = c.id
                Store.calendarName = "${c.name} (${c.account})"
                calName = Store.calendarName
                pick = false
            }
        )
    }
    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text("Gelerntes zurücksetzen?") },
            text = { Text("Die App vergisst alle gelernten Symbole. Namen und Uhrzeiten der Dienste bleiben erhalten.") },
            confirmButton = {
                TextButton(onClick = {
                    setDienste(dienste.map { it.copy(samples = emptyList(), thumb = null) })
                    confirmReset = false
                }) { Text("Zurücksetzen") }
            },
            dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Abbrechen") } }
        )
    }
}


/** Erstellt ein Bild aller erkannten Kaestchen (nur eigene Zeile) und oeffnet „Teilen“. */
fun shareDiagnostic(ctx: Context, scan: ScanState) {
    try {
        val cols = 4
        val tileW = 300
        val tileH = 150
        val rows = (scan.entries.size + cols - 1) / cols
        val out = android.graphics.Bitmap.createBitmap(cols * tileW, rows * tileH, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(android.graphics.Color.WHITE)
        val paint = android.graphics.Paint().apply {
            color = android.graphics.Color.BLACK
            textSize = 18f
            isAntiAlias = true
        }
        val filter = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
        scan.entries.forEachIndexed { i, e ->
            val x = (i % cols) * tileW
            val y = (i / cols) * tileH
            val ih = 100
            val iw = e.cell.icon.width * ih / e.cell.icon.height.coerceAtLeast(1)
            c.drawBitmap(e.cell.icon, null, android.graphics.Rect(x + 4, y + 4, x + 4 + iw, y + 4 + ih), filter)
            e.cell.timeImg?.let { ti ->
                val tw = (ti.width * ih / ti.height.coerceAtLeast(1)).coerceAtMost(tileW - iw - 16)
                c.drawBitmap(ti, null, android.graphics.Rect(x + iw + 10, y + 4, x + iw + 10 + tw, y + 4 + ih), filter)
            }
            val label = String.format(Locale.GERMAN, "%02d: %s", e.cell.day, e.cell.iconText.take(22))
            c.drawText(label, (x + 4).toFloat(), (y + ih + 28).toFloat(), paint)
        }
        val dir = File(ctx.cacheDir, "diag").apply { mkdirs() }
        val f = File(dir, "diagnose.png")
        java.io.FileOutputStream(f).use { out.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        out.recycle()
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(android.content.Intent.EXTRA_STREAM, uri)
            addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(android.content.Intent.createChooser(send, "Diagnosebild teilen"))
    } catch (e: Exception) {
        android.widget.Toast.makeText(ctx, "Diagnosebild konnte nicht erstellt werden: ${e.message}", android.widget.Toast.LENGTH_LONG).show()
    }
}


/** Grosse Ansicht eines Kaestchens, solange der Finger auf dem Bild liegt. */
@Composable
fun ZoomOverlay(e: DayEntry) {
    Box(
        Modifier.fillMaxSize().background(Color(0xAA000000)),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.fillMaxWidth(0.9f).background(Color.White).padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text("Tag ${e.cell.day}", fontWeight = FontWeight.Bold, color = Color.Black)
            Spacer(Modifier.height(8.dp))
            Image(
                e.cell.icon.asImageBitmap(), null,
                Modifier.fillMaxWidth().aspectRatio(e.cell.icon.width.toFloat() / e.cell.icon.height.coerceAtLeast(1)),
                contentScale = ContentScale.Fit
            )
            e.cell.timeImg?.let { ti ->
                Spacer(Modifier.height(8.dp))
                Image(ti.asImageBitmap(), null, Modifier.fillMaxWidth(0.6f).height(120.dp), contentScale = ContentScale.Fit)
            }
        }
    }
}
