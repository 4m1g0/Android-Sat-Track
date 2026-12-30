package org.lizardapps.sat.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.RssFeed
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.lizardapps.sat.PassAlarms
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.PrefsData

private var screenHolders = 0

/** The screen does not turn off while this is composed and [enabled]; by default, what the settings say. */
@Composable
fun KeepScreenOn(enabled: Boolean? = null) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val view = LocalView.current
    val on = enabled ?: prefs.keepScreenOn
    DisposableEffect(on, view) {
        if (on) { screenHolders++; view.keepScreenOn = true }
        onDispose { if (on && --screenHolders == 0) view.keepScreenOn = false }
    }
}

@Composable
internal fun StationTopBar(title: String, nav: Nav) = Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton({ nav.back() }) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.station_back)) }
    Text(title, style = MaterialTheme.typography.titleLarge)
}

@Composable
fun MoreScreen(nav: Nav) {
    var about by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())) {
        Entry(Icons.Outlined.RssFeed, R.string.station_sources) { nav.sources() }
        Entry(Icons.Outlined.LocationOn, R.string.station_title) { nav.station() }
        Entry(Icons.Outlined.Settings, R.string.station_settings) { nav.settings() }
        var help by rememberSaveable { mutableStateOf(false) }
        Entry(Icons.AutoMirrored.Outlined.HelpOutline, R.string.help_title) { help = true }
        if (help) Glossary { help = false }
        HorizontalDivider()
        Text(stringResource(R.string.more_advanced), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleSmall)
        Entry(Icons.Outlined.Tune, R.string.station_control_title, R.string.more_control) { nav.control(null) }
        Entry(Icons.Outlined.Info, R.string.station_about) { about = true }
    }
    if (about) About { about = false }
}

@Composable
private fun Entry(icon: ImageVector, label: Int, about: Int? = null, onClick: () -> Unit) = ListItem(
    { Text(stringResource(label)) }, Modifier.clickable(onClick = onClick), leadingContent = { Icon(icon, null) },
    supportingContent = about?.let { { Text(stringResource(it)) } })

@Composable
private fun About(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val version = remember { context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty() }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.station_close)) } },
        title = { Text("${stringResource(R.string.app_name)} $version") },
        text = { Text(stringResource(R.string.station_licences), Modifier.verticalScroll(rememberScrollState())) },
    )
}

@Composable
fun SettingsScreen(nav: Nav) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        StationTopBar(stringResource(R.string.station_settings), nav)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp)) {
            Header(R.string.station_section_general)
            Flag(R.string.station_utc, prefs.utc) { v -> copy(utc = v) }
            Flag(R.string.station_keep_on, prefs.keepScreenOn) { v -> copy(keepScreenOn = v) }
            Flag(R.string.station_wifi_only, prefs.wifiOnly) { v -> copy(wifiOnly = v) }
            Header(R.string.station_section_passes)
            Options(R.string.station_mask, listOf(0.0, 3.0, 5.0, 10.0, 15.0), prefs.mask, { "%.0f°".format(it) }) { v -> copy(mask = v) }
            Options(R.string.station_min_el, listOf(0.0, 5.0, 10.0, 20.0, 30.0), prefs.minMaxEl, { "%.0f°".format(it) }) { v -> copy(minMaxEl = v) }
            Notifications(prefs)
            HorizontalDivider()
            var advanced by rememberSaveable { mutableStateOf(prefs.rotatorHost.isNotBlank() || prefs.rigHost.isNotBlank()) }
            TextButton({ advanced = !advanced }, Modifier.fillMaxWidth()) {
                Text(stringResource(if (advanced) R.string.settings_advanced_hide else R.string.settings_advanced_show))
            }
            if (!advanced) return@Column
            Header(R.string.station_rotator)
            Host(prefs.rotatorHost, prefs.rotatorPort, { v -> copy(rotatorHost = v) }) { v -> copy(rotatorPort = v) }
            Options(
                R.string.station_range, listOf(0.0 to 360.0, -180.0 to 180.0, 0.0 to 450.0), prefs.rotatorMinAz to prefs.rotatorMaxAz,
                { "%.0f° … %.0f°".format(it.first, it.second) },
            ) { v -> copy(rotatorMinAz = v.first, rotatorMaxAz = v.second) }
            Flag(R.string.station_flip, prefs.rotatorFlip) { v -> copy(rotatorFlip = v) }
            Header(R.string.station_radio)
            Host(prefs.rigHost, prefs.rigPort, { v -> copy(rigHost = v) }) { v -> copy(rigPort = v) }
            Flag(R.string.station_split, prefs.rigSplit) { v -> copy(rigSplit = v) }
        }
    }
}

@Composable
private fun Notifications(prefs: PrefsData) {
    val context = LocalContext.current
    fun allowed() = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    var permitted by remember { mutableStateOf(allowed()) }
    var exact by remember { mutableStateOf(PassAlarms.canBeExact(context)) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { permitted = allowed(); exact = PassAlarms.canBeExact(context) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { permitted = it }
    val open = { action: String ->
        val intent = Intent(action)
        if (action == Settings.ACTION_APP_NOTIFICATION_SETTINGS) intent.putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        else intent.data = Uri.fromParts("package", context.packageName, null)
        context.startActivity(intent)
    }
    Flag(R.string.station_notify, prefs.notify) { v ->
        if (v && !permitted && Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        copy(notify = v)
    }
    if (!prefs.notify) return
    Text(stringResource(R.string.station_notify_favourites, prefs.favourites.size), style = MaterialTheme.typography.bodySmall)
    // After two refusals the system does not ask again: only its settings remain.
    if (!permitted) TextButton({ open(Settings.ACTION_APP_NOTIFICATION_SETTINGS) }) { Text(stringResource(R.string.station_notify_denied)) }
    if (!exact && Build.VERSION.SDK_INT >= 31) TextButton({ open(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) }) {
        Text(stringResource(R.string.station_exact_alarms))
    }
    Options(R.string.station_notify_minutes, listOf(2, 5, 10, 15, 30), prefs.notifyMinutes, { "$it min" }) { v -> copy(notifyMinutes = v) }
    Options(R.string.station_notify_min_el, listOf(0.0, 10.0, 20.0, 40.0, 60.0), prefs.notifyMinEl, { "%.0f°".format(it) }) { v ->
        copy(notifyMinEl = v)
    }
    val from = prefs.notifyQuietFrom
    val to = prefs.notifyQuietTo
    Flag(R.string.station_quiet, from != null && to != null) { v ->
        copy(notifyQuietFrom = if (v) 23 else null, notifyQuietTo = if (v) 8 else null)
    }
    if (from != null && to != null) {
        Hour(R.string.station_quiet_from, from) { copy(notifyQuietFrom = it) }
        Hour(R.string.station_quiet_to, to) { copy(notifyQuietTo = it) }
    }
}

@Composable
private fun Header(label: Int) {
    HorizontalDivider()
    Text(stringResource(label), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Flag(label: Int, checked: Boolean, change: PrefsData.(Boolean) -> PrefsData) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(stringResource(label), Modifier.weight(1f))
    Switch(checked, { v -> Prefs.update { it.change(v) } })
}

@Composable
private fun <T> Options(label: Int, values: List<T>, chosen: T, text: (T) -> String, change: PrefsData.(T) -> PrefsData) {
    Text(stringResource(label))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (value in values) FilterChip(value == chosen, { Prefs.update { it.change(value) } }, { Text(text(value)) })
    }
}

@Composable
private fun Hour(label: Int, hour: Int, change: PrefsData.(Int) -> PrefsData) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(stringResource(label), Modifier.weight(1f))
    TextButton({ Prefs.update { it.change((hour + 23) % 24) } }) { Text("−") }
    Text("%02d:00".format(hour))
    TextButton({ Prefs.update { it.change((hour + 1) % 24) } }) { Text("+") }
}

@Composable
private fun Host(host: String, port: Int, changeHost: PrefsData.(String) -> PrefsData, changePort: PrefsData.(Int) -> PrefsData) {
    var portText by remember { mutableStateOf(port.toString()) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            host, { v -> Prefs.update { it.changeHost(v.trim()) } }, Modifier.weight(1f), singleLine = true,
            label = { Text(stringResource(R.string.station_host)) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        OutlinedTextField(
            portText,
            { v ->
                portText = v.filter(Char::isDigit).take(5)
                portText.toIntOrNull()?.takeIf { it in 1..65535 }?.let { p -> Prefs.update { it.changePort(p) } }
            },
            Modifier.weight(0.45f), singleLine = true, label = { Text(stringResource(R.string.station_port)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
    }
}
