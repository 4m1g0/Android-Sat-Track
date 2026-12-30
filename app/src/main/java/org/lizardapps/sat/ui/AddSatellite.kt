package org.lizardapps.sat.ui

import android.content.ClipboardManager
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lizardapps.sat.R
import org.lizardapps.sat.appScope
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.Http
import org.lizardapps.sat.core.Elements
import org.lizardapps.sat.core.ElementsParser
import org.lizardapps.sat.core.ParseResult
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlin.math.PI
import kotlin.math.sqrt

/** A screen over the current one, with a title and a close button. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FullScreenDialog(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit) =
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Scaffold(
            Modifier.fillMaxSize().imePadding(),
            topBar = {
                TopAppBar(
                    title = { Text(title) },
                    navigationIcon = {
                        IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, stringResource(R.string.catalog_close)) }
                    },
                )
            },
        ) { inner -> Column(Modifier.fillMaxSize().padding(inner)) { content() } }
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSatelliteDialog(onDismiss: () -> Unit) = FullScreenDialog(stringResource(R.string.catalog_add_satellite), onDismiss) {
    var tab by rememberSaveable { mutableStateOf(0) }
    var report by remember { mutableStateOf<Pair<Int, List<String>>?>(null) }
    val scope = rememberCoroutineScope()
    fun add(text: String) { scope.launch { report = appScope.async { Catalog.addManual(text) }.await() } }
    PrimaryTabRow(tab) {
        listOf(R.string.catalog_add_paste, R.string.catalog_add_manual, R.string.catalog_add_number).forEachIndexed { i, label ->
            Tab(tab == i, onClick = { tab = i }, text = { Text(stringResource(label)) })
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (tab) {
            0 -> PasteTab(::add)
            1 -> ManualTab { elements -> scope.launch { appScope.async { Catalog.addManual(elements) }.await(); onDismiss() } }
            else -> NumberTab(::add, onDismiss)
        }
    }
    report?.let { (count, errors) ->
        val close = { report = null; if (errors.isEmpty()) onDismiss() }
        AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.catalog_added, count)) },
            text = {
                if (errors.isNotEmpty()) Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (e in errors.take(50)) Text(e, color = MaterialTheme.colorScheme.error)
                }
            },
            confirmButton = { TextButton(onClick = close) { Text(stringResource(R.string.catalog_ok)) } },
        )
    }
}

@Composable
private fun PasteTab(onAdd: (String) -> Unit) {
    val context = LocalContext.current
    var text by rememberSaveable { mutableStateOf("") }
    var preview by remember { mutableStateOf<ParseResult?>(null) }
    LaunchedEffect(text) {
        preview = null
        if (text.isBlank()) return@LaunchedEffect
        delay(300)
        preview = withContext(Dispatchers.Default) { ElementsParser.parse(text) }
    }
    OutlinedTextField(
        text, { text = it },
        label = { Text(stringResource(R.string.catalog_paste_label)) },
        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 280.dp),
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
            clip?.takeIf { it.itemCount > 0 }?.let { text = it.getItemAt(0).coerceToText(context).toString() }
        }) { Text(stringResource(R.string.catalog_paste_button)) }
        Button(onClick = { onAdd(text) }, enabled = !preview?.elements.isNullOrEmpty()) { Text(stringResource(R.string.catalog_add)) }
    }
    preview?.let { p ->
        Text(stringResource(R.string.catalog_recognised, p.elements.size, p.format), style = MaterialTheme.typography.titleSmall)
        for (e in p.elements.take(20)) PreviewLine(e)
        if (p.elements.size > 20) Text("…")
        for (error in p.errors.take(20)) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PreviewLine(e: Elements) {
    val age = (System.currentTimeMillis() - e.epochMs) / 86_400_000
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("${e.name} (${e.noradId})", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.catalog_days, age), color = ageColor(age), style = MaterialTheme.typography.bodyMedium)
    }
}

/** ISO date and time in UTC (the Z and the time are optional) or the YYDDD.DDDDDDDD of a TLE. */
private fun parseEpoch(text: String): Double? = runCatching {
    val t = text.trim()
    if (Regex("""\d{5}(\.\d+)?""").matches(t)) {
        val yy = t.substring(0, 2).toInt()
        val day = t.substring(2).toDouble()
        require(day >= 1 && day < 367)
        val year = LocalDate.of(if (yy < 57) 2000 + yy else 1900 + yy, 1, 1)
        year.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + (day - 1) * 86_400_000
    } else {
        val iso = t.removeSuffix("Z").replace(' ', 'T')
        val date = if ('T' in iso) LocalDateTime.parse(iso) else LocalDate.parse(iso).atStartOfDay()
        date.toInstant(ZoneOffset.UTC).toEpochMilli().toDouble()
    }
}.getOrNull()

private fun parseNumber(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

/** Right ascension of the orbit that crosses the equator northwards at [hours] of mean local solar time. */
private fun raanFromLtan(hours: Double, epochMs: Double): Double {
    val daysFromJ2000 = (epochMs - 946_728_000_000.0) / 86_400_000
    val meanSun = 280.460 + 0.9856474 * daysFromJ2000
    return (meanSun + 15 * (hours - 12)).mod(360.0)
}

private fun parseHours(text: String): Double? {
    val m = Regex("""(\d{1,2}):(\d{2})""").matchEntire(text.trim()) ?: return parseNumber(text)?.takeIf { it >= 0 && it < 24 }
    val (h, min) = m.destructured
    return (h.toInt() + min.toInt() / 60.0).takeIf { h.toInt() < 24 && min.toInt() < 60 }
}

@Composable
private fun Field(value: String, onChange: (String) -> Unit, @StringRes label: Int, valid: Boolean, number: Boolean = true) =
    OutlinedTextField(
        value, onChange, label = { Text(stringResource(label)) }, singleLine = true, isError = !valid && value.isNotEmpty(),
        keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text),
        modifier = Modifier.fillMaxWidth(),
    )

@Composable
private fun ManualTab(onAdd: (Elements) -> Unit) {
    var planned by rememberSaveable { mutableStateOf(false) }
    var useLtan by rememberSaveable { mutableStateOf(false) }
    var name by rememberSaveable { mutableStateOf("") }
    var number by rememberSaveable { mutableStateOf(generateSequence(99_000) { it + 1 }.first { Catalog.satellite(it) == null }.toString()) }
    var epoch by rememberSaveable {
        mutableStateOf(DateTimeFormatter.ISO_INSTANT.format(Instant.now().truncatedTo(ChronoUnit.SECONDS)))
    }
    var inclination by rememberSaveable { mutableStateOf("") }
    var raan by rememberSaveable { mutableStateOf("") }
    var ltan by rememberSaveable { mutableStateOf("10:30") }
    var eccentricity by rememberSaveable { mutableStateOf("") }
    var argPerigee by rememberSaveable { mutableStateOf("0") }
    var meanAnomaly by rememberSaveable { mutableStateOf("0") }
    var meanMotion by rememberSaveable { mutableStateOf("") }
    var perigee by rememberSaveable { mutableStateOf("") }
    var apogee by rememberSaveable { mutableStateOf("") }

    fun angle(text: String, max: Double = 360.0) = parseNumber(text)?.takeIf { it in 0.0..max }
    val id = number.trim().toIntOrNull()?.takeIf { it in 1..999_999_999 }
    val time = parseEpoch(epoch)
    val inc = angle(inclination, 180.0)
    val argp = angle(argPerigee)
    val anomaly = angle(meanAnomaly)
    val hours = parseHours(ltan)
    val node = if (planned && useLtan) time?.let { t -> hours?.let { raanFromLtan(it, t) } } else angle(raan)
    val hp = parseNumber(perigee)?.takeIf { it in 80.0..100_000.0 }
    val ha = parseNumber(apogee)?.takeIf { it in 80.0..400_000.0 && (hp == null || it >= hp) }
    val ecc = if (planned) {
        if (hp != null && ha != null) (ha - hp) / (ha + hp + 2 * EARTH_RADIUS_KM) else null
    } else parseNumber(eccentricity)?.takeIf { it >= 0 && it < 1 }
    val motion = if (planned) {
        if (hp != null && ha != null) {
            val a = EARTH_RADIUS_KM + (hp + ha) / 2
            sqrt(EARTH_MU / (a * a * a)) * 86_400 / (2 * PI)
        } else null
    } else parseNumber(meanMotion)?.takeIf { it > 0 && it < 18 }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!planned, onClick = { planned = false }, label = { Text(stringResource(R.string.catalog_manual_elements)) })
        FilterChip(planned, onClick = { planned = true }, label = { Text(stringResource(R.string.catalog_manual_planned)) })
    }
    Field(name, { name = it }, R.string.catalog_field_name, name.isNotBlank(), number = false)
    Field(number, { number = it }, R.string.catalog_field_number, id != null)
    Field(epoch, { epoch = it }, R.string.catalog_field_epoch, time != null, number = false)
    if (planned) {
        Field(perigee, { perigee = it }, R.string.catalog_field_perigee_height, hp != null)
        Field(apogee, { apogee = it }, R.string.catalog_field_apogee_height, ha != null)
    }
    Field(inclination, { inclination = it }, R.string.catalog_field_inclination, inc != null)
    if (planned) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(!useLtan, onClick = { useLtan = false }, label = { Text(stringResource(R.string.catalog_raan_short)) })
        FilterChip(useLtan, onClick = { useLtan = true }, label = { Text(stringResource(R.string.catalog_ltan_short)) })
    }
    if (planned && useLtan) Field(ltan, { ltan = it }, R.string.catalog_field_ltan, hours != null, number = false)
    else Field(raan, { raan = it }, R.string.catalog_field_raan, node != null)
    if (!planned) Field(eccentricity, { eccentricity = it }, R.string.catalog_field_eccentricity, ecc != null)
    Field(argPerigee, { argPerigee = it }, R.string.catalog_field_arg_perigee, argp != null)
    Field(meanAnomaly, { meanAnomaly = it }, R.string.catalog_field_mean_anomaly, anomaly != null)
    if (!planned) Field(meanMotion, { meanMotion = it }, R.string.catalog_field_mean_motion, motion != null)

    val elements = if (name.isBlank() || id == null || time == null || inc == null || node == null || ecc == null || argp == null ||
        anomaly == null || motion == null
    ) null else Elements(
        name = name.trim(), noradId = id, epochMs = time, meanMotion = motion, eccentricity = ecc, inclination = inc, raan = node,
        argPerigee = argp, meanAnomaly = anomaly,
    )
    Catalog.satellite(id ?: 0)?.let {
        Text(stringResource(R.string.catalog_number_taken, it.name), color = MaterialTheme.colorScheme.secondary)
    }
    Button(onClick = { elements?.let(onAdd) }, enabled = elements != null) { Text(stringResource(R.string.catalog_add)) }
}

private fun celestrakUrl(noradId: Int) = "https://celestrak.org/NORAD/elements/gp.php?CATNR=$noradId&FORMAT=json"

@Composable
private fun NumberTab(onAdd: (String) -> Unit, onDone: () -> Unit) {
    var number by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<Elements?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val notFound = stringResource(R.string.catalog_number_not_found)
    val id = number.trim().toIntOrNull()?.takeIf { it in 1..999_999_999 }
    Field(number, { number = it; found = null; error = null }, R.string.catalog_field_number, id != null)
    Button(enabled = id != null && !busy, onClick = {
        busy = true; found = null; error = null
        scope.launch {
            try {
                text = Http.get(celestrakUrl(id!!)).body?.decodeToString().orEmpty()
                found = withContext(Dispatchers.Default) { ElementsParser.parse(text) }.elements.firstOrNull()
                if (found == null) error = notFound
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            }
            busy = false
        }
    }) { Text(stringResource(R.string.catalog_search)) }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    found?.let { e ->
        PreviewLine(e)
        Text(stringResource(R.string.catalog_number_note), style = MaterialTheme.typography.bodySmall)
        Button(onClick = { onAdd(text) }) { Text(stringResource(R.string.catalog_add)) }
        OutlinedButton(onClick = {
            Catalog.addUrl(e.name, celestrakUrl(e.noradId), 12)
            onDone()
        }) { Text(stringResource(R.string.catalog_number_as_source)) }
    }
}
