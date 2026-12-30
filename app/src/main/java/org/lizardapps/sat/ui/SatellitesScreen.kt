package org.lizardapps.sat.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PlaylistRemove
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.lizardapps.sat.R
import org.lizardapps.sat.data.Catalog
import org.lizardapps.sat.data.CatalogState
import org.lizardapps.sat.data.Clock
import org.lizardapps.sat.data.Group
import org.lizardapps.sat.data.PassStore
import org.lizardapps.sat.data.Prefs
import org.lizardapps.sat.data.PrefsData
import org.lizardapps.sat.data.View
import org.lizardapps.sat.core.Elements
import org.lizardapps.sat.core.Pass
import org.lizardapps.sat.core.Satellite
import org.lizardapps.sat.core.Station
import java.util.UUID
import kotlin.math.PI
import kotlin.math.cbrt
import kotlin.math.roundToInt

private enum class Order(@StringRes val label: Int) {
    NAME(R.string.catalog_order_name),
    ELEVATION(R.string.catalog_order_elevation),
    NEXT_PASS(R.string.catalog_order_next_pass),
    HEIGHT(R.string.catalog_order_height),
    AGE(R.string.catalog_order_age),
}

private const val ALL = "all"
private const val FAVOURITES = "fav"
private const val UP = "up"
private const val SOURCE = "s:"
private const val GROUP = "g:"

internal const val EARTH_RADIUS_KM = 6378.137
internal const val EARTH_MU = 398_600.4418

/** Semi-major axis from the mean motion, km. */
internal fun semiMajorAxis(e: Elements): Double {
    val n = e.meanMotion * 2 * PI / 86_400
    return cbrt(EARTH_MU / (n * n))
}

internal fun toggleFavourite(noradId: Int) =
    Prefs.update { it.copy(favourites = if (noradId in it.favourites) it.favourites - noradId else it.favourites + noradId) }

private suspend fun select(
    catalog: CatalogState, prefs: PrefsData, passes: List<Pass>, station: Station, query: String, filter: String, order: Order,
): List<Satellite> = withContext(Dispatchers.Default) {
    val ids: Set<Int>? = when {
        filter == FAVOURITES -> prefs.favourites
        filter.startsWith(SOURCE) -> catalog.bySource[filter.removePrefix(SOURCE)]?.mapTo(HashSet()) { it.noradId }
        filter.startsWith(GROUP) -> prefs.groups.find { it.id == filter.removePrefix(GROUP) }?.members
        else -> null
    }
    val text = query.trim()
    val designator = text.replace("-", "")
    var list = catalog.all.values.filter { s ->
        (ids == null || s.id in ids) && (text.isEmpty() || s.name.contains(text, true) || s.id.toString().contains(text) ||
            designator.isNotEmpty() && s.elements.intlDes.replace("-", "").contains(designator, true))
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    var elevation: Map<Int, Double> = emptyMap()
    if (filter == UP || order == Order.ELEVATION) {
        val t = Clock.now()
        elevation = HashMap<Int, Double>(list.size * 2).also { map ->
            list.forEachIndexed { i, s ->
                if (i % 500 == 0) ensureActive()
                s.look(station, t)?.let { map[s.id] = it.el }
            }
        }
        if (filter == UP) list = list.filter { (elevation[it.id] ?: -90.0) > 0 }
    }
    when (order) {
        Order.NAME -> list
        Order.ELEVATION -> list.sortedByDescending { elevation[it.id] ?: -100.0 }
        Order.NEXT_PASS -> {
            val t = Clock.now()
            val next = HashMap<Int, Long>()
            for (p in passes) if (p.losMs > t) next.merge(p.noradId, p.aosMs, ::minOf)
            list.sortedBy { next[it.id] ?: Long.MAX_VALUE }
        }
        Order.HEIGHT -> list.sortedBy { it.elements.meanMotion }      // highest first
        Order.AGE -> list.sortedByDescending { it.elements.epochMs }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SatellitesScreen(nav: Nav) {
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val passState by PassStore.flow.collectAsStateWithLifecycle()
    val clock by Clock.flow.collectAsStateWithLifecycle()
    val station = prefs.stations.getOrNull(prefs.station) ?: prefs.stations.first()
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf(ALL) }
    var order by rememberSaveable { mutableStateOf(Order.NAME) }
    var selection by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    val selected = remember(selection) { selection.toHashSet() }
    // A source or group that was removed filters nothing.
    val filter = chosen.takeIf {
        !(it.startsWith(SOURCE) && catalog.sources.none { s -> SOURCE + s.id == it }) &&
            !(it.startsWith(GROUP) && prefs.groups.none { g -> GROUP + g.id == it })
    } ?: ALL
    var result by remember { mutableStateOf<List<Satellite>?>(null) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var grouping by rememberSaveable { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    val list = rememberLazyListState()
    val tick = rememberNow(2000)

    val passes = if (order == Order.NEXT_PASS) passState.passes else emptyList()
    LaunchedEffect(query, filter, order, catalog.all, catalog.bySource, prefs.favourites, prefs.groups, station, passes, clock) {
        if (result != null) delay(150)
        while (true) {
            val new = select(catalog, prefs, passes, station, query, filter, order)
            // Stay at the same position when the elevations reorder the list, instead of following the first key.
            list.requestScrollToItem(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
            result = new
            if (filter != UP && order != Order.ELEVATION) break
            delay(10_000)
        }
    }
    fun choose(f: String) { chosen = f; list.requestScrollToItem(0) }
    fun toggle(id: Int) { selection = if (id in selected) selection - id else selection + id }
    BackHandler(selection.isNotEmpty()) { selection = emptyList() }

    Scaffold(
        topBar = {
            if (selection.isEmpty()) TopAppBar(
                title = { Text(stringResource(R.string.catalog_title, result?.size ?: 0)) },
                actions = {
                    Box {
                        IconButton(onClick = { sortMenu = true }) {
                            Icon(Icons.AutoMirrored.Outlined.Sort, stringResource(R.string.catalog_order))
                        }
                        DropdownMenu(sortMenu, onDismissRequest = { sortMenu = false }) {
                            for (o in Order.entries) DropdownMenuItem(
                                text = { Text(stringResource(o.label)) },
                                leadingIcon = { if (o == order) Icon(Icons.Outlined.CheckCircle, null) },
                                onClick = { order = o; sortMenu = false; list.requestScrollToItem(0) },
                            )
                        }
                    }
                    IconButton(onClick = { managing = true }) { Icon(Icons.Outlined.Folder, stringResource(R.string.catalog_groups)) }
                    TextButton(onClick = { nav.sources() }) { Text(stringResource(R.string.catalog_sources)) }
                },
            ) else TopAppBar(
                title = { Text(stringResource(R.string.catalog_selected, selection.size)) },
                navigationIcon = {
                    IconButton(onClick = { selection = emptyList() }) { Icon(Icons.Outlined.Close, stringResource(R.string.catalog_close)) }
                },
                actions = {
                    IconButton(onClick = { selection = result.orEmpty().map { it.id } }) {
                        Icon(Icons.Outlined.SelectAll, stringResource(R.string.catalog_select_all))
                    }
                    IconButton(onClick = { grouping = true }) {
                        Icon(Icons.AutoMirrored.Outlined.PlaylistAdd, stringResource(R.string.catalog_add_to_group))
                    }
                    if (filter.startsWith(GROUP)) IconButton(onClick = {
                        Prefs.update { p ->
                            p.copy(groups = p.groups.map { if (GROUP + it.id == filter) it.copy(members = it.members - selected) else it })
                        }
                        selection = emptyList()
                    }) { Icon(Icons.Outlined.PlaylistRemove, stringResource(R.string.catalog_remove_from_group)) }
                    val allFavourite = prefs.favourites.containsAll(selected)
                    IconButton(onClick = {
                        Prefs.update { it.copy(favourites = if (allFavourite) it.favourites - selected else it.favourites + selected) }
                        selection = emptyList()
                    }) {
                        Icon(
                            if (allFavourite) Icons.Outlined.StarOutline else Icons.Outlined.Star,
                            stringResource(if (allFavourite) R.string.catalog_favourite_remove else R.string.catalog_favourite_add),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (selection.isEmpty()) FloatingActionButton(onClick = { adding = true }) {
                Icon(Icons.Outlined.Add, stringResource(R.string.catalog_add_satellite))
            }
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner)) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it; list.requestScrollToItem(0) },
                placeholder = { Text(stringResource(R.string.catalog_search_hint)) },
                leadingIcon = { Icon(Icons.Outlined.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                        Icon(Icons.Outlined.Close, stringResource(R.string.catalog_clear))
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            )
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val chips = listOf(
                    ALL to R.string.catalog_filter_all, FAVOURITES to R.string.catalog_filter_favourites, UP to R.string.catalog_filter_up,
                )
                items(chips, key = { it.first }) { (key, label) ->
                    FilterChip(filter == key, onClick = { choose(key) }, label = { Text(stringResource(label)) })
                }
                items(catalog.sources.filter { it.enabled }, key = { SOURCE + it.id }) { s ->
                    FilterChip(filter == SOURCE + s.id, onClick = { choose(SOURCE + s.id) }, label = { Text(sourceName(s)) })
                }
                items(prefs.groups, key = { GROUP + it.id }) { g ->
                    FilterChip(
                        filter == GROUP + g.id, onClick = { choose(GROUP + g.id) }, label = { Text(g.name) },
                        leadingIcon = { Icon(Icons.Outlined.Folder, null, Modifier.size(18.dp)) },
                    )
                }
            }
            if (order == Order.NEXT_PASS) Text(
                stringResource(R.string.catalog_next_pass_note), Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            val found = result
            if (found == null || catalog.updating.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (found != null && found.isEmpty()) Text(
                stringResource(if (catalog.all.isEmpty()) R.string.catalog_empty else R.string.catalog_no_match),
                Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 88.dp)) {
                items(found.orEmpty(), key = { it.id }) { sat ->
                    SatelliteRow(
                        sat, tick, station, favourite = sat.id in prefs.favourites, selected = sat.id in selected,
                        onClick = { if (selection.isEmpty()) nav.satellite(sat.id) else toggle(sat.id) },
                        onLongClick = { toggle(sat.id) },
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
    }
    if (adding) AddSatelliteDialog { adding = false }
    if (managing) GroupsDialog(nav) { managing = false }
    if (grouping) AddToGroupDialog(selected, onDismiss = { grouping = false }, onDone = { grouping = false; selection = emptyList() })
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SatelliteRow(
    sat: Satellite, tick: State<Long>, station: Station, favourite: Boolean, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit,
) {
    // Read here, so that only the visible rows are computed again.
    val t = tick.value
    val look = remember(sat, station, t) { sat.look(station, t) }
    val e = sat.elements
    val age = (System.currentTimeMillis() - e.epochMs) / 86_400_000
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier.fillMaxWidth().background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick).heightIn(min = 56.dp).padding(start = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).background(satelliteColor(sat.id), CircleShape))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(sat.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text(
                stringResource(R.string.catalog_row_orbit, sat.id, e.periodMinutes.roundToInt(), (semiMajorAxis(e) - EARTH_RADIUS_KM).roundToInt()),
                maxLines = 1, style = MaterialTheme.typography.bodySmall, color = muted,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                look?.let { "%.0f° / %.0f°".format(it.el, it.az) } ?: "—",
                style = MaterialTheme.typography.bodyMedium, color = look?.takeIf { it.el > 0 }?.let { elevationColor(it.el) } ?: muted,
            )
            Text(stringResource(R.string.catalog_days, age), style = MaterialTheme.typography.bodySmall, color = ageColor(age))
        }
        IconButton(onClick = { toggleFavourite(sat.id) }) {
            Icon(
                if (favourite) Icons.Outlined.Star else Icons.Outlined.StarOutline,
                stringResource(if (favourite) R.string.catalog_favourite_remove else R.string.catalog_favourite_add),
                tint = if (favourite) MaterialTheme.colorScheme.secondary else muted,
            )
        }
    }
}

@Composable
internal fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, label = { Text(stringResource(R.string.catalog_field_name)) }, singleLine = true) },
        confirmButton = {
            TextButton(onClick = { onOk(name.trim()) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.catalog_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.catalog_cancel)) } },
    )
}

private fun newGroup(name: String, members: Set<Int>) =
    Prefs.update { it.copy(groups = it.groups + Group(UUID.randomUUID().toString(), name, members)) }

/** Adds [members] to a group that exists or to a new one. */
@Composable
internal fun AddToGroupDialog(members: Set<Int>, onDismiss: () -> Unit, onDone: () -> Unit = onDismiss) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    var naming by rememberSaveable { mutableStateOf(false) }
    if (naming) NameDialog(stringResource(R.string.catalog_new_group), "", { naming = false }) { newGroup(it, members); onDone() }
    else AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.catalog_add_to_group)) },
        text = {
            LazyColumn {
                items(prefs.groups, key = { it.id }) { g ->
                    Text(
                        "${g.name} (${g.members.size})",
                        Modifier.fillMaxWidth().clickable {
                            Prefs.update { p -> p.copy(groups = p.groups.map { if (it.id == g.id) it.copy(members = it.members + members) else it }) }
                            onDone()
                        }.padding(vertical = 14.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { naming = true }) { Text(stringResource(R.string.catalog_new_group)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.catalog_cancel)) } },
    )
}

@Composable
private fun GroupsDialog(nav: Nav, onDismiss: () -> Unit) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.catalog_groups)) },
        text = {
            LazyColumn {
                if (prefs.groups.isEmpty()) item { Text(stringResource(R.string.catalog_groups_hint)) }
                for (g in prefs.groups) {
                    item(key = g.id) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${g.name} (${g.members.size})",
                                Modifier.weight(1f).clickable { open = g.id.takeIf { it != open } }.padding(vertical = 14.dp),
                            )
                            IconButton(onClick = { renaming = g.id }) { Icon(Icons.Outlined.Edit, stringResource(R.string.catalog_rename)) }
                            IconButton(onClick = { deleting = g.id }) { Icon(Icons.Outlined.Delete, stringResource(R.string.catalog_delete)) }
                        }
                    }
                    if (open == g.id) items(g.members.sorted(), key = { "${g.id}/$it" }) { id ->
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                catalog.all[id]?.name ?: "#$id",
                                Modifier.weight(1f).clickable { onDismiss(); nav.satellite(id) }.padding(vertical = 14.dp),
                            )
                            IconButton(onClick = {
                                Prefs.update { p -> p.copy(groups = p.groups.map { if (it.id == g.id) it.copy(members = it.members - id) else it }) }
                            }) { Icon(Icons.Outlined.Close, stringResource(R.string.catalog_remove_from_group)) }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { creating = true }) { Text(stringResource(R.string.catalog_new_group)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.catalog_close)) } },
    )
    if (creating) NameDialog(stringResource(R.string.catalog_new_group), "", { creating = false }) { newGroup(it, emptySet()); creating = false }
    prefs.groups.find { it.id == renaming }?.let { g ->
        NameDialog(stringResource(R.string.catalog_rename), g.name, { renaming = null }) { name ->
            Prefs.update { p -> p.copy(groups = p.groups.map { if (it.id == g.id) it.copy(name = name) else it }) }
            renaming = null
        }
    }
    prefs.groups.find { it.id == deleting }?.let { g ->
        ConfirmDialog(stringResource(R.string.catalog_delete_question, g.name), { deleting = null }) {
            Prefs.update { p ->
                p.copy(groups = p.groups.filter { it.id != g.id }, view = if (p.view == View.OfGroup(g.id)) View.All else p.view)
            }
            deleting = null
        }
    }
}

@Composable
internal fun ConfirmDialog(question: String, onDismiss: () -> Unit, onYes: () -> Unit) = AlertDialog(
    onDismissRequest = onDismiss,
    text = { Text(question) },
    confirmButton = { TextButton(onClick = onYes) { Text(stringResource(R.string.catalog_delete)) } },
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.catalog_cancel)) } },
)
