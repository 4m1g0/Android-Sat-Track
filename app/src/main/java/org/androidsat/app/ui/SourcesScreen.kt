package org.androidsat.app.ui

import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import org.androidsat.app.R
import org.androidsat.app.appScope
import org.androidsat.app.data.Catalog
import org.androidsat.app.data.Preset
import org.androidsat.app.data.Prefs
import org.androidsat.app.data.Radios
import org.androidsat.app.data.Source
import org.androidsat.app.data.View

private const val HOUR_MS = 3_600_000L
private val updateChoices = listOf(2, 6, 12, 24, 72, 0)

@Composable
internal fun sourceName(source: Source): String =
    if (source.id == Catalog.MANUAL) stringResource(R.string.catalog_source_manual) else source.name

/** A length of time, roughly: minutes, hours or days. */
@Composable
private fun span(ms: Long): String = when {
    ms < HOUR_MS -> stringResource(R.string.catalog_minutes, ms.coerceAtLeast(0) / 60_000)
    ms < 48 * HOUR_MS -> stringResource(R.string.catalog_hours, ms / HOUR_MS)
    else -> stringResource(R.string.catalog_whole_days, ms / (24 * HOUR_MS))
}

private fun follow(id: String) {
    Catalog.now.sources.find { it.id == id }?.takeIf { !it.enabled }?.let { Catalog.edit(it.copy(enabled = true)) }
    Prefs.update { it.copy(view = View.Source(id)) }
}

/** Updates in the scope of the application: leaving the screen must not cut a download. */
private suspend fun updateNow(id: String): String? = appScope.async { Catalog.update(id, force = true) }.await()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesScreen(nav: Nav) {
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val now by rememberNow(30_000)
    var menu by remember { mutableStateOf(false) }
    var presets by rememberSaveable { mutableStateOf(false) }
    var newAddress by rememberSaveable { mutableStateOf(false) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    /** Source that was just added, to show what came out of it. */
    var added by rememberSaveable { mutableStateOf<String?>(null) }
    var picked by rememberSaveable { mutableStateOf<Uri?>(null) }
    var replacing by rememberSaveable { mutableStateOf<String?>(null) }
    var fileError by rememberSaveable { mutableStateOf<String?>(null) }
    val updatedOk = stringResource(R.string.catalog_update_done)

    fun say(text: String) { scope.launch { snackbar.showSnackbar(text) } }
    fun update(id: String) { scope.launch { say(updateNow(id) ?: updatedOk) } }
    fun import(uri: Uri, name: String, replace: String?) {
        val before = Catalog.now.sources.map { it.id }.toSet()
        scope.launch {
            val error = appScope.async { Catalog.importFile(context.applicationContext, uri, name, replace) }.await()
            if (error != null) fileError = error
            else if (replace != null) say(updatedOk)
            else added = Catalog.now.sources.find { it.id !in before }?.id
        }
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = replacing
        replacing = null
        if (uri == null) return@rememberLauncherForActivityResult
        val source = Catalog.now.sources.find { it.id == id }
        if (source != null) import(uri, source.name, source.id) else picked = uri
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.catalog_sources)) },
                navigationIcon = {
                    IconButton(onClick = { nav.back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.catalog_back)) }
                },
                actions = {
                    IconButton(onClick = {
                        scope.launch {
                            val errors = Catalog.now.sources.filter { it.enabled && it.kind == Source.Kind.URL }
                                .mapNotNull { s -> updateNow(s.id)?.let { "${s.name}: $it" } }
                            say(errors.joinToString("\n").ifEmpty { updatedOk })
                        }
                    }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.catalog_update_all)) }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        floatingActionButton = {
            Box {
                ExtendedFloatingActionButton(
                    onClick = { menu = true },
                    icon = { Icon(Icons.Outlined.Add, null) },
                    text = { Text(stringResource(R.string.catalog_add_source)) },
                )
                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem({ Text(stringResource(R.string.catalog_from_address)) }, onClick = { menu = false; newAddress = true })
                    DropdownMenuItem(
                        { Text(stringResource(R.string.catalog_from_file)) }, onClick = { menu = false; openFile.launch(arrayOf("*/*")) },
                    )
                    DropdownMenuItem({ Text(stringResource(R.string.catalog_from_celestrak)) }, onClick = { menu = false; presets = true })
                }
            }
        },
    ) { inner ->
        LazyColumn(Modifier.fillMaxSize().padding(inner), contentPadding = PaddingValues(bottom = 88.dp)) {
            items(catalog.sources, key = { it.id }) { s ->
                SourceCard(
                    s, now,
                    updating = s.id in catalog.updating,
                    following = prefs.view == View.Source(s.id),
                    onUpdate = { update(s.id) },
                    onEdit = { editing = s.id },
                    onDelete = { deleting = s.id },
                    onReplace = { replacing = s.id; openFile.launch(arrayOf("*/*")) },
                )
            }
            item { SatnogsCard(now) { text -> say(text ?: updatedOk) } }
        }
    }

    if (presets) PresetsDialog({ presets = false }) { preset -> presets = false; added = Catalog.addPreset(preset).id }
    if (newAddress) SourceDialog(null, { newAddress = false }) { s ->
        newAddress = false
        added = Catalog.addUrl(s.name, s.url, s.updateHours, s.user, s.password).id
    }
    catalog.sources.find { it.id == editing }?.let { source ->
        SourceDialog(source, { editing = null }) { s ->
            editing = null
            Catalog.edit(s)
        }
    }
    catalog.sources.find { it.id == deleting }?.let { s ->
        ConfirmDialog(stringResource(R.string.catalog_delete_question, s.name), { deleting = null }) {
            deleting = null
            Catalog.remove(s.id)
            Prefs.update { if (it.view == View.Source(s.id)) it.copy(view = View.All) else it }
        }
    }
    picked?.let { uri ->
        val fileName = remember(uri) {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }.orEmpty().substringBeforeLast('.')
        }
        NameDialog(stringResource(R.string.catalog_from_file), fileName, { picked = null }) { name -> picked = null; import(uri, name, null) }
    }
    catalog.sources.find { it.id == added }?.let { s -> AddedDialog(s, s.id in catalog.updating) { added = null } }
    fileError?.let {
        AlertDialog(
            onDismissRequest = { fileError = null },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { fileError = null }) { Text(stringResource(R.string.catalog_ok)) } },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceCard(
    s: Source, now: Long, updating: Boolean, following: Boolean,
    onUpdate: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit, onReplace: () -> Unit,
) = Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val real = System.currentTimeMillis()
    Column(Modifier.padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(sourceName(s), style = MaterialTheme.typography.titleMedium)
                val kind = when (s.kind) {
                    Source.Kind.URL -> R.string.catalog_kind_url
                    Source.Kind.FILE -> R.string.catalog_kind_file
                    Source.Kind.MANUAL -> R.string.catalog_kind_manual
                }
                Text(stringResource(R.string.catalog_source_summary, stringResource(kind), s.count), color = muted)
            }
            if (following) Icon(Icons.Outlined.CheckCircle, stringResource(R.string.catalog_following), tint = MaterialTheme.colorScheme.tertiary)
            Switch(s.enabled, { Catalog.edit(s.copy(enabled = it)) }, Modifier.padding(start = 8.dp))
        }
        if (updating) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
        if (s.kind != Source.Kind.MANUAL) Text(
            if (s.fetchedMs == 0L) stringResource(R.string.catalog_never_updated)
            else stringResource(R.string.catalog_updated_ago, span(real - s.fetchedMs)),
        )
        if (s.count > 0 && s.newestEpochMs > 0) {
            val newest = (real - s.newestEpochMs) / (24 * HOUR_MS)
            val oldest = (real - s.oldestEpochMs) / (24 * HOUR_MS)
            Row {
                Text(stringResource(R.string.catalog_newest, newest), color = ageColor(newest))
                Text(" · ")
                Text(stringResource(R.string.catalog_oldest, oldest), color = ageColor(oldest))
            }
        }
        if (s.kind == Source.Kind.URL && s.enabled) {
            val hours = if (s.updateHours == 0) 0 else maxOf(s.updateHours, Catalog.minHours(s.url))
            val wait = maxOf(s.fetchedMs, s.triedMs) + hours * HOUR_MS - real
            Text(
                when {
                    hours == 0 -> stringResource(R.string.catalog_only_by_hand)
                    wait <= 0 -> stringResource(R.string.catalog_update_due)
                    else -> stringResource(R.string.catalog_next_update, span(wait))
                },
                color = muted,
            )
        }
        s.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!following) TextButton(onClick = { follow(s.id) }) { Text(stringResource(R.string.catalog_follow)) }
            if (s.kind == Source.Kind.URL) {
                TextButton(onClick = onUpdate, enabled = !updating) { Text(stringResource(R.string.catalog_update_now)) }
                TextButton(onClick = onEdit) { Text(stringResource(R.string.catalog_edit)) }
            }
            if (s.kind == Source.Kind.FILE) TextButton(onClick = onReplace) { Text(stringResource(R.string.catalog_replace_file)) }
            if (s.id != Catalog.MANUAL) TextButton(onClick = onDelete) { Text(stringResource(R.string.catalog_delete)) }
        }
    }
}

@Composable
private fun SatnogsCard(now: Long, onResult: (String?) -> Unit) = Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
    // Collected to read the date again when the database changes.
    val radios by Radios.flow.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val updated = remember(radios, busy, now) { Radios.updatedMs }
    Column(Modifier.padding(12.dp)) {
        Text(stringResource(R.string.catalog_satnogs), style = MaterialTheme.typography.titleMedium)
        Text(
            if (updated == 0L) stringResource(R.string.catalog_never_updated)
            else stringResource(R.string.catalog_updated_ago, span(System.currentTimeMillis() - updated)),
        )
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
        TextButton(enabled = !busy, onClick = {
            busy = true
            scope.launch {
                onResult(appScope.async { Radios.update(force = true) }.await())
                busy = false
            }
        }) { Text(stringResource(R.string.catalog_update_now)) }
    }
}

@Composable
private fun AddedDialog(s: Source, updating: Boolean, onDismiss: () -> Unit) {
    // Without satellites and without an error the download has not started yet.
    val busy = updating || s.count == 0 && s.error == null
    val failed = !busy && s.count == 0
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(sourceName(s)) },
        text = {
            Column {
                when {
                    busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    s.count > 0 -> Text(stringResource(R.string.catalog_source_loaded, s.count))
                    else -> Text(s.error.orEmpty(), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            if (!busy && !failed) TextButton(onClick = { follow(s.id); onDismiss() }) { Text(stringResource(R.string.catalog_follow)) }
            if (failed) TextButton(onClick = { Catalog.remove(s.id); onDismiss() }) { Text(stringResource(R.string.catalog_delete)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(if (failed) R.string.catalog_keep else R.string.catalog_close)) }
        },
    )
}

private fun defaultName(url: String): String {
    val uri = Uri.parse(url)
    return uri.getQueryParameter("GROUP") ?: uri.lastPathSegment?.substringBeforeLast('.') ?: uri.host.orEmpty()
}

/** A new address ([source] null) or the edition of one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceDialog(source: Source?, onDismiss: () -> Unit, onOk: (Source) -> Unit) {
    var name by rememberSaveable { mutableStateOf(source?.name.orEmpty()) }
    var url by rememberSaveable { mutableStateOf(source?.url.orEmpty()) }
    var hours by rememberSaveable { mutableStateOf(source?.updateHours ?: 12) }
    var user by rememberSaveable { mutableStateOf(source?.user.orEmpty()) }
    var password by rememberSaveable { mutableStateOf(source?.password.orEmpty()) }
    var shown by remember { mutableStateOf(false) }
    val address = url.trim()
    val full = if ("://" in address) address else "https://$address"
    val valid = (full.startsWith("http://") || full.startsWith("https://")) && !Uri.parse(full).host.isNullOrEmpty() && ' ' !in address
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (source == null) R.string.catalog_from_address else R.string.catalog_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    url, { url = it }, label = { Text(stringResource(R.string.catalog_address)) },
                    placeholder = { Text("https://example.org/fossa.tle") },
                    supportingText = { Text(stringResource(R.string.catalog_address_hint)) },
                    isError = url.isNotEmpty() && !valid, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    name, { name = it }, label = { Text(stringResource(R.string.catalog_field_name)) },
                    placeholder = { if (valid) Text(defaultName(full)) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.catalog_update_every), Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (h in updateChoices) FilterChip(hours == h, onClick = { hours = h }, label = {
                        Text(if (h == 0) stringResource(R.string.catalog_only_by_hand) else stringResource(R.string.catalog_hours, h.toLong()))
                    })
                }
                OutlinedTextField(
                    user, { user = it }, label = { Text(stringResource(R.string.catalog_user)) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    password, { password = it }, label = { Text(stringResource(R.string.catalog_password)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    visualTransformation = if (shown) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { shown = !shown }) {
                            Icon(
                                if (shown) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                stringResource(R.string.catalog_show_password),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (address.startsWith("http://") && password.isNotEmpty()) Text(
                    stringResource(R.string.catalog_insecure), color = MaterialTheme.colorScheme.secondary,
                )
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                val base = source ?: Source(id = "", name = "", kind = Source.Kind.URL)
                val label = name.trim().ifEmpty { defaultName(full) }
                onOk(base.copy(name = label, url = full, updateHours = hours, user = user, password = password))
            }) { Text(stringResource(R.string.catalog_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.catalog_cancel)) } },
    )
}

@Composable
private fun PresetsDialog(onDismiss: () -> Unit, onAdd: (Preset) -> Unit) =
    FullScreenDialog(stringResource(R.string.catalog_from_celestrak), onDismiss) {
        val catalog by Catalog.flow.collectAsStateWithLifecycle()
        var query by rememberSaveable { mutableStateOf("") }
        OutlinedTextField(
            query, { query = it }, label = { Text(stringResource(R.string.catalog_search)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        )
        LazyColumn(Modifier.fillMaxSize()) {
            items(Catalog.presets.filter { it.name.contains(query.trim(), true) || it.id.contains(query.trim(), true) }, key = { it.id }) { p ->
                val added = catalog.sources.any { it.url == p.url }
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = !added) { onAdd(p) }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(p.name, Modifier.weight(1f))
                    if (added) Text(stringResource(R.string.catalog_already_added), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
