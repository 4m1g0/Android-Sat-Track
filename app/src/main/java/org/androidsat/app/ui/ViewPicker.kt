package org.androidsat.app.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.androidsat.app.R
import org.androidsat.app.data.Catalog
import org.androidsat.app.data.Prefs
import org.androidsat.app.data.View

/** Button with a menu that chooses which satellites are followed (PrefsData.view): favourites, a source, a group or all, with their number. */
@Composable
fun ViewPicker(nav: Nav, modifier: Modifier = Modifier) {
    val prefs by Prefs.flow.collectAsStateWithLifecycle()
    val catalog by Catalog.flow.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }

    val favourites = stringResource(R.string.globe_view_favourites) to prefs.favourites.count { it in catalog.all }
    val all = stringResource(R.string.globe_view_all) to catalog.all.size
    val choices: List<Pair<View, Pair<String, Int>>> = buildList {
        add(View.Favourites to favourites)
        add(View.All to all)
        for (s in catalog.sources) if (s.enabled) add(View.Source(s.id) to (s.name to catalog.bySource[s.id].orEmpty().size))
        for (g in prefs.groups) add(View.OfGroup(g.id) to (g.name to g.members.count { it in catalog.all }))
    }
    val current = choices.firstOrNull { it.first == prefs.view }?.second

    Box(modifier) {
        TextButton({ open = true }, Modifier.heightIn(min = 48.dp)) {
            Text(
                current?.let { "${it.first} (${it.second})" } ?: stringResource(R.string.globe_view_choose),
                Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Outlined.ArrowDropDown, null)
        }
        DropdownMenu(open, { open = false }) {
            for ((view, label) in choices) DropdownMenuItem(
                text = { Text("${label.first} (${label.second})") },
                trailingIcon = { if (view == prefs.view) Icon(Icons.Outlined.Check, null) },
                onClick = { open = false; Prefs.update { it.copy(view = view) } },
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = { Text(stringResource(R.string.globe_manage_sources)) },
                leadingIcon = { Icon(Icons.Outlined.Tune, null) },
                onClick = { open = false; nav.sources() },
            )
        }
    }
}
